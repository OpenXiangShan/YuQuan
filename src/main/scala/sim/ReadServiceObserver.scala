/***************************************************************************************
 * Copyright (c) 2026 Beijing Institute of Open Source Chip (BOSC)
 * Copyright (c) 2026 Institute of Computing Technology, Chinese Academy of Sciences (ICT, CAS)
 * YuQuan is licensed under Mulan PSL v2.
 * You may obtain a copy at http://license.coscl.org.cn/MulanPSL2
 ***************************************************************************************/
package OpenMc.sim

import chisel3._
import chisel3.util._
import OpenMc.AXI_PARAM

class ReadServiceSample extends Bundle {
  val firstCycles = UInt(32.W)
  val firstSamples = UInt(16.W)
  val lastCycles = UInt(32.W)
  val lastSamples = UInt(16.W)
  val trackingDropped = UInt(16.W)
  val untrackedBeats = UInt(16.W)
  val untrackedLast = UInt(16.W)
  val unsafeCycles = UInt(16.W)
}

/** Passive end-to-end MC service observation. Starts at ordinary upstream AR
  * acceptance and includes transparent, completed-hit, inflight-bind and replay
  * paths. This is mixed-source MC service, NOT CPU-demand-only or ROB latency.
  */
class ReadServiceObserver(slots: Int = 64) extends Module {
  require(slots >= 2)
  val io = IO(new Bundle {
    val start = Flipped(Valid(UInt(AXI_PARAM.AXI_IDW.W)))
    val response = Flipped(Valid(new Bundle {
      val id = UInt(AXI_PARAM.AXI_IDW.W)
      val last = Bool()
    }))
    val events = Output(new ReadServiceSample)
  })
  io.events := 0.U.asTypeOf(new ReadServiceSample)
  private val indexBits = log2Ceil(slots)
  val tick = RegInit(0.U(32.W))
  tick := tick + 1.U
  val valid = RegInit(VecInit(Seq.fill(slots)(false.B)))
  val firstSeen = Reg(Vec(slots, Bool()))
  val ids = Reg(Vec(slots, UInt(AXI_PARAM.AXI_IDW.W)))
  val started = Reg(Vec(slots, UInt(32.W)))
  val pending = RegInit(0.U(32.W))
  val suspended = RegInit(false.B)
  val unsafe = RegInit(false.B)
  val free = VecInit(valid.map(v => !v))
  val freeIndex = PriorityEncoder(free)
  val matches = VecInit((0 until slots).map(i => valid(i) && ids(i) === io.response.bits.id))
  // Same-ID AXI completions are ordered. Choose the oldest timestamp, not the
  // smallest slot: a younger request can reuse a lower slot. Balanced tree.
  def oldest(xs: Seq[(Bool, UInt, UInt)]): (Bool, UInt, UInt) = {
    if (xs.size == 1) xs.head else {
      val (left, right) = xs.splitAt(xs.size / 2)
      val a = oldest(left); val b = oldest(right)
      val chooseB = b._1 && (!a._1 || b._2 > a._2)
      (a._1 || b._1, Mux(chooseB, b._2, a._2), Mux(chooseB, b._3, a._3))
    }
  }
  val chosen = oldest((0 until slots).map(i => (matches(i), tick - started(i), i.U(indexBits.W))))
  val matched = chosen._1 && !unsafe
  val index = chosen._3
  val direct = io.start.valid && io.response.valid && pending === 0.U &&
    io.start.bits === io.response.bits.id && !matched && !unsafe && !suspended
  val allocate = io.start.valid && !suspended && !unsafe && free.asUInt.orR
  val last = io.response.valid && io.response.bits.last
  when(io.start.valid || last) {
    when(last && pending === 0.U && !io.start.valid) { unsafe := true.B }
    pending := pending + io.start.valid.asUInt - (last && (pending =/= 0.U || io.start.valid)).asUInt
  }
  when(io.start.valid && !allocate) { suspended := true.B }
  when(last && pending === 1.U && !io.start.valid) { suspended := false.B }
  io.events.trackingDropped := io.start.valid && !allocate
  io.events.unsafeCycles := unsafe
  when(io.response.valid) {
    when(matched) {
      when(!firstSeen(index)) {
        io.events.firstSamples := 1.U
        io.events.firstCycles := tick - started(index)
        firstSeen(index) := true.B
      }
      when(io.response.bits.last) {
        io.events.lastSamples := 1.U
        io.events.lastCycles := tick - started(index)
        valid(index) := false.B
      }
    }.elsewhen(direct) {
      io.events.firstSamples := 1.U
      io.events.lastSamples := io.response.bits.last
    }.otherwise {
      io.events.untrackedBeats := 1.U
      io.events.untrackedLast := io.response.bits.last
    }
  }
  when(allocate && !(direct && last)) {
    valid(freeIndex) := true.B
    ids(freeIndex) := io.start.bits
    started(freeIndex) := tick
    firstSeen(freeIndex) := direct
  }
}
