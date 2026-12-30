/***************************************************************************************
 * Copyright (c) 2026 Beijing Institute of Open Source Chip (BOSC)
 * Copyright (c) 2026 Institute of Computing Technology, Chinese Academy of Sciences (ICT, CAS)
 * YuQuan is licensed under Mulan PSL v2.
 * You may obtain a copy at http://license.coscl.org.cn/MulanPSL2
 * THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND.
 ***************************************************************************************/
package OpenMc.sim

import chisel3._
import chisel3.util._
import OpenMc.AXI_PARAM

class PrefetchWriteRange extends Bundle {
  val firstLine = UInt((AXI_PARAM.AXI_ADDRW - 6).W)
  val lastLine = UInt((AXI_PARAM.AXI_ADDRW - 6).W)
}

/** Ordinary AW/W/B is transparent; only marked envelopes terminate locally.
  * A descriptor may be reserved at the first AW offer so W can progress even
  * when a subordinate waits for WVALID before accepting AW. Production sizes
  * descriptors above the original Baiyang routing bound, not as a new credit.
  */
class PrefetchWriteIngress(depth: Int = 512, hazardSlots: Int = 0) extends Module {
  require(depth >= 2 && isPow2(depth))
  private val precise = if (hazardSlots == 0) depth else hazardSlots.min(depth)
  require(precise > 0)
  private val summary = if (precise < depth) 1 else 0
  private val ptrBits = log2Ceil(depth)
  private val hints = depth.min(4)
  private class Entry extends Bundle {
    val aw = new YuQuanAxiAddrBits
    val hint = Bool()
    val awDone = Bool()
    val wDone = Bool()
    val bad = Bool()
    val serial = UInt(log2Ceil(depth + 1).W)
    val response = new YuQuanAxiBBits
  }
  val io = IO(new Bundle {
    val up = new YuQuanAxiIO
    val down = Flipped(new YuQuanAxiIO)
    val hint = Valid(UInt(AXI_PARAM.AXI_ADDRW.W))
    val writeAccepted = Valid(new PrefetchWriteRange)
    val activeWrites = Output(Vec(precise + summary, Valid(new PrefetchWriteRange)))
  })
  io.down.ar <> io.up.ar
  io.up.r <> io.down.r
  private val entries = Reg(Vec(depth, new Entry))
  val occupied = RegInit(VecInit(Seq.fill(depth)(false.B)))
  val pendingAw = RegInit(false.B)
  val pendingIndex = Reg(UInt(ptrBits.W))
  val hintLive = RegInit(VecInit(Seq.fill(hints)(false.B)))
  val hintOwner = Reg(Vec(hints, UInt(ptrBits.W)))
  val free = VecInit(occupied.map(v => !v))
  val hintFree = VecInit(hintLive.map(v => !v))
  val incomingHint = io.up.aw.bits.user(0)
  val available = pendingAw || (free.asUInt.orR && (!incomingHint || hintFree.asUInt.orR))
  val reserve = io.up.aw.valid && !pendingAw && available
  val allocIndex = Mux(pendingAw, pendingIndex, PriorityEncoder(free))
  io.down.aw.valid := io.up.aw.valid && !incomingHint && available
  io.down.aw.bits := io.up.aw.bits
  io.up.aw.ready := available && (incomingHint || io.down.aw.ready)

  private val incoming = WireDefault(0.U.asTypeOf(new Entry))
  incoming.aw := io.up.aw.bits
  incoming.hint := incomingHint
  incoming.awDone := false.B
  incoming.serial := PopCount(occupied) - io.up.b.fire.asUInt
  incoming.response.id := io.up.aw.bits.id
  incoming.bad := incomingHint && (io.up.aw.bits.len =/= 0.U ||
    io.up.aw.bits.size =/= 5.U || io.up.aw.bits.burst =/= 1.U || io.up.aw.bits.addr(5, 0) =/= 0.U)
  val wOrder = Module(new Queue(UInt(ptrBits.W), depth, flow = true, pipe = true))
  wOrder.io.enq.valid := reserve
  wOrder.io.enq.bits := allocIndex
  when(reserve) {
    assert(wOrder.io.enq.ready)
    occupied(allocIndex) := true.B
    entries(allocIndex) := incoming
    when(incomingHint) {
      hintLive(PriorityEncoder(hintFree)) := true.B
      hintOwner(PriorityEncoder(hintFree)) := allocIndex
    }
    when(!io.up.aw.fire) { pendingAw := true.B; pendingIndex := allocIndex }
  }
  when(io.up.aw.fire) {
    pendingAw := false.B
    entries(allocIndex).awDone := true.B
    when(!incomingHint) { assert(io.up.aw.bits.burst === 1.U, "Ordinary writes require INCR bursts") }
  }
  when(pendingAw) {
    assert(io.up.aw.valid, "An unaccepted AW cannot be withdrawn")
    assert(io.up.aw.bits.asUInt === entries(pendingIndex).aw.asUInt, "An unaccepted AW cannot change")
  }

  val wIndex = wOrder.io.deq.bits
  private val head = Mux(reserve && wOrder.io.count === 0.U, incoming, entries(wIndex))
  val wBeat = RegInit(0.U(AXI_PARAM.AXI_LENW.W))
  val wLast = wBeat === head.aw.len
  val goodHint = !head.bad && io.up.w.bits.strb === 0.U && io.up.w.bits.last === wLast
  io.down.w.valid := io.up.w.valid && wOrder.io.deq.valid && !head.hint
  io.down.w.bits := io.up.w.bits
  io.up.w.ready := wOrder.io.deq.valid && (head.hint || io.down.w.ready)
  wOrder.io.deq.ready := io.up.w.fire && wLast
  io.hint.valid := io.up.w.fire && head.hint && wLast && goodHint
  io.hint.bits := head.aw.addr
  when(io.up.w.fire) {
    assert(io.up.w.bits.last === wLast, "AWLEN/WLAST mismatch")
    when(head.hint && (io.up.w.bits.strb =/= 0.U || io.up.w.bits.last =/= wLast)) {
      entries(wIndex).bad := true.B
    }
    when(wLast) {
      entries(wIndex).wDone := true.B
      entries(wIndex).response.resp := Mux(head.hint && !goodHint, 2.U, 0.U)
      wBeat := 0.U
    }.otherwise { wBeat := wBeat + 1.U }
  }

  private def older(a: UInt, b: UInt): Bool = a < b
  // Balanced selection avoids a depth-long priority chain and quadratic age masks.
  private def oldest(items: Seq[(Bool, UInt, UInt)]): (Bool, UInt, UInt) = {
    if (items.size == 1) items.head else oldest(items.grouped(2).map { pair =>
      val a = pair.head; val b = pair(1)
      val pickA = a._1 && (!b._1 || older(a._2, b._2))
      (a._1 || b._1, Mux(pickA, a._2, b._2), Mux(pickA, a._3, b._3))
    }.toSeq)
  }
  private def hasOlder(index: UInt): Bool = VecInit((0 until depth).map(i =>
    occupied(i) && entries(i).aw.id === entries(index).aw.id &&
      older(entries(i).serial, entries(index).serial))).asUInt.orR
  val normal = oldest((0 until depth).map(i =>
    (occupied(i) && !entries(i).hint && entries(i).aw.id === io.down.b.bits.id,
      entries(i).serial, i.U(ptrBits.W))))
  val normalEligible = normal._1 && !hasOlder(normal._3)
  val hint = oldest((0 until hints).map { h =>
    val index = hintOwner(h)
    (hintLive(h) && occupied(index) && entries(index).awDone && entries(index).wDone && !hasOlder(index),
      entries(index).serial, index)
  })
  val held = RegInit(false.B)
  val heldHint = RegInit(false.B)
  val heldIndex = Reg(UInt(ptrBits.W))
  val preferHint = RegInit(false.B)
  val chooseHint = Mux(held, heldHint,
    hint._1 && (!(io.down.b.valid && normalEligible) || preferHint))
  val retireIndex = Mux(held, heldIndex, Mux(chooseHint, hint._3, normal._3))
  io.up.b.valid := Mux(chooseHint, hint._1, io.down.b.valid && normalEligible)
  io.up.b.bits := Mux(chooseHint, entries(retireIndex).response, io.down.b.bits)
  io.down.b.ready := !chooseHint && normalEligible && io.up.b.ready
  when(io.down.b.valid) { assert(normal._1, "Unexpected downstream write response ID") }
  when(io.up.b.valid && !io.up.b.ready) {
    held := true.B; heldHint := chooseHint; heldIndex := retireIndex
  }
  when(io.up.b.fire) {
    assert(occupied(retireIndex))
    assert(entries(retireIndex).awDone || (io.up.aw.fire && allocIndex === retireIndex))
    assert(entries(retireIndex).wDone || (io.up.w.fire && wLast && wIndex === retireIndex))
    occupied(retireIndex) := false.B
    held := false.B
    preferHint := !chooseHint
    // Rank is the number of older live descriptors, so it cannot wrap even
    // when an old normal response is withheld across arbitrarily many hints.
    for (i <- 0 until depth) {
      when(occupied(i) && entries(i).serial > entries(retireIndex).serial) {
        entries(i).serial := entries(i).serial - 1.U
      }
    }
    for (h <- 0 until hints) {
      when(hintLive(h) && hintOwner(h) === retireIndex) { hintLive(h) := false.B }
    }
  }

  private def range(aw: YuQuanAxiAddrBits): PrefetchWriteRange = {
    val result = Wire(new PrefetchWriteRange)
    val length = (aw.len +& 1.U) << aw.size
    val aligned = (aw.addr >> aw.size) << aw.size
    result.firstLine := aw.addr >> 6
    result.lastLine := (aligned +& length - 1.U) >> 6
    result
  }
  io.writeAccepted.valid := io.up.aw.fire && !incomingHint
  io.writeAccepted.bits := range(io.up.aw.bits)
  for (i <- 0 until precise) {
    io.activeWrites(i).valid := occupied(i) && !entries(i).hint && entries(i).awDone
    io.activeWrites(i).bits := range(entries(i).aw)
  }
  if (summary != 0) {
    // Unknown-overflow ranges conservatively stop speculation, never normal AW.
    io.activeWrites(precise).valid := VecInit((precise until depth).map(i =>
      occupied(i) && !entries(i).hint && entries(i).awDone)).asUInt.orR
    io.activeWrites(precise).bits.firstLine := 0.U
    io.activeWrites(precise).bits.lastLine := Fill(AXI_PARAM.AXI_ADDRW - 6, true.B)
  }
}
