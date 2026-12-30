package OpenMc

import chisel3._
import chisel3.util._

class SharedNativeTag(tagBits: Int) extends Bundle {
  val tag = UInt(tagBits.W)
  val valid = Bool()
  val dirty = Bool()
  val ready = Bool()
}

/** One canonical native-cache tag table and one native data SRAM. The normal
  * cache pipeline keeps synchronous tag reads; the prefetch bypass decision
  * uses an indexed combinational read of the very same tags, not a second cache.
  * Normal array operations win. Clean speculative lines are hidden from the
  * legacy cache namespace until explicitly allocated by that pipeline.
  */
class SharedNativeCacheArray(sets: Int, ways: Int, lifetime: Int = 4095) extends Module {
  require(sets >= 2 && isPow2(sets) && ways >= 1 && isPow2(ways) && lifetime > 0)
  private val setBits = log2Ceil(sets)
  private val lineBits = BUNDLE_PARAM.ADDR_WIDTH - 6
  private val tagBits = lineBits - setBits
  private val wayBits = log2Ceil(ways).max(1)
  val io = IO(new Bundle {
    val prefetch = new NativeCachePrefetchPort
    val normalTagRead = Flipped(Decoupled(UInt(setBits.W)))
    val normalTagResponse = Output(Vec(ways, new SharedNativeTag(tagBits)))
    val normalTagWrite = Flipped(Decoupled(new Bundle {
      val set = UInt(setBits.W)
      val waymask = UInt(ways.W)
      val data = new SharedNativeTag(tagBits)
    }))
    val normalDataRead = Flipped(Decoupled(UInt(setBits.W)))
    val normalDataResponse = Output(Vec(ways, UInt(512.W)))
    val normalDataWrite = Flipped(Decoupled(new Bundle {
      val set = UInt(setBits.W)
      val waymask = UInt(ways.W)
      val data = UInt(512.W)
    }))
  })
  private val pf = io.prefetch
  private val tags = RegInit(VecInit(Seq.fill(sets)(VecInit(Seq.fill(ways)(
    0.U.asTypeOf(new SharedNativeTag(tagBits)))))))
  private val owner = RegInit(VecInit(Seq.fill(sets)(VecInit(Seq.fill(ways)(false.B)))))
  private val age = Reg(Vec(sets, Vec(ways, UInt(log2Ceil(lifetime + 1).W))))
  private val victim = RegInit(VecInit(Seq.fill(sets)(0.U(wayBits.W))))
  private def set(line: UInt): UInt = line(setBits - 1, 0)
  private def tag(line: UInt): UInt = line >> setBits
  private def overlap(line: UInt): Bool = pf.invalidate.valid &&
    line >= pf.invalidate.bits.firstLine && line <= pf.invalidate.bits.lastLine
  private def matches(line: UInt): UInt = VecInit((0 until ways).map(w =>
    pf.enable && owner(set(line))(w) && tags(set(line))(w).valid &&
      tags(set(line))(w).ready && !tags(set(line))(w).dirty && age(set(line))(w) =/= 0.U &&
      tags(set(line))(w).tag === tag(line) && !overlap(line) &&
      !(io.normalTagWrite.valid && io.normalTagWrite.bits.set === set(line) && io.normalTagWrite.bits.waymask(w)) &&
      !(io.normalDataWrite.valid && io.normalDataWrite.bits.set === set(line) && io.normalDataWrite.bits.waymask(w))
  )).asUInt
  val hits = matches(pf.lookup.bits)
  pf.hit := hits.orR
  pf.probeHit := matches(pf.probeLine).orR

  val data = Module(new NativeCacheDataArray(sets, ways))
  val pending = RegNext(pf.lookup.fire, false.B)
  val readWay = RegEnable(PriorityEncoder(hits), pf.lookup.fire)
  val responseValid = RegInit(false.B)
  val responseData = Reg(UInt(512.W))
  when(pending) {
    responseValid := true.B
    responseData := data.io.data(if (ways == 1) 0.U else readWay)
  }.elsewhen(pf.response.fire) { responseValid := false.B }
  pf.response.valid := responseValid
  pf.response.bits := responseData

  val fs = set(pf.fill.bits.line)
  val existing = matches(pf.fill.bits.line)
  val replaceable = VecInit((0 until ways).map(w => !tags(fs)(w).valid ||
    (tags(fs)(w).ready && !tags(fs)(w).dirty))).asUInt
  val freeWays = VecInit((0 until ways).map(w => !tags(fs)(w).valid ||
    (owner(fs)(w) && age(fs)(w) === 0.U))).asUInt
  val fallback = Mux(replaceable(victim(fs)), victim(fs), PriorityEncoder(replaceable))
  val fw = if (ways == 1) 0.U else Mux(existing.orR, PriorityEncoder(existing),
    Mux(freeWays.orR, PriorityEncoder(freeWays), fallback))
  val normalPortBusy = io.normalTagRead.valid || io.normalTagWrite.valid ||
    io.normalDataRead.valid || io.normalDataWrite.valid
  pf.fill.ready := pf.enable && !overlap(pf.fill.bits.line) && replaceable.orR && !normalPortBusy
  val fill = pf.fill.fire
  pf.lookup.ready := pf.hit && !normalPortBusy && !pending && !responseValid && !fill
  data.io.read.valid := io.normalDataRead.valid || pf.lookup.fire
  data.io.read.bits := Mux(io.normalDataRead.valid, io.normalDataRead.bits, set(pf.lookup.bits))
  io.normalDataRead.ready := data.io.read.ready
  io.normalDataResponse := Mux(RegNext(io.normalDataRead.fire, false.B), data.io.data,
    0.U.asTypeOf(data.io.data))
  data.io.write.valid := io.normalDataWrite.valid || fill
  data.io.write.bits.set := Mux(io.normalDataWrite.valid, io.normalDataWrite.bits.set, fs)
  data.io.write.bits.waymask := Mux(io.normalDataWrite.valid, io.normalDataWrite.bits.waymask, UIntToOH(fw, ways))
  data.io.write.bits.data := Mux(io.normalDataWrite.valid, io.normalDataWrite.bits.data, pf.fill.bits.data)
  io.normalDataWrite.ready := data.io.write.ready
  io.normalTagWrite.ready := true.B
  io.normalTagRead.ready := !io.normalTagWrite.valid
  val normalTags = Wire(Vec(ways, new SharedNativeTag(tagBits)))
  normalTags := tags(io.normalTagRead.bits)
  for (w <- 0 until ways) {
    normalTags(w).valid := tags(io.normalTagRead.bits)(w).valid && !owner(io.normalTagRead.bits)(w)
  }
  val normalTagResponse = RegEnable(normalTags, io.normalTagRead.fire)
  io.normalTagResponse := Mux(RegNext(io.normalTagRead.fire, false.B), normalTagResponse,
    0.U.asTypeOf(normalTagResponse))

  val expirations = Wire(Vec(sets * ways, Bool()))
  val invalidations = Wire(Vec(sets * ways, Bool()))
  for (s <- 0 until sets; w <- 0 until ways) {
    val line = (tags(s)(w).tag << setBits) | s.U
    val live = owner(s)(w) && tags(s)(w).valid
    val expire = live && (!pf.enable || age(s)(w) === 0.U)
    val invalid = live && overlap(line) && !expire
    expirations(s * ways + w) := expire
    invalidations(s * ways + w) := invalid
    when(live && age(s)(w) =/= 0.U) { age(s)(w) := age(s)(w) - 1.U }
    when(expire || invalid) { tags(s)(w).valid := false.B; owner(s)(w) := false.B }
    when(pf.lookup.fire && set(pf.lookup.bits) === s.U && hits(w)) {
      tags(s)(w).valid := false.B
      owner(s)(w) := false.B
    }
    when(io.normalDataWrite.fire && io.normalDataWrite.bits.set === s.U && io.normalDataWrite.bits.waymask(w) && owner(s)(w)) {
      tags(s)(w).valid := false.B
      owner(s)(w) := false.B
    }
    when(fill && fs === s.U && fw === w.U) {
      tags(s)(w).tag := tag(pf.fill.bits.line)
      tags(s)(w).valid := true.B
      tags(s)(w).dirty := false.B
      tags(s)(w).ready := true.B
      owner(s)(w) := true.B
      age(s)(w) := lifetime.U
    }
    when(io.normalTagWrite.fire && io.normalTagWrite.bits.set === s.U && io.normalTagWrite.bits.waymask(w)) {
      tags(s)(w) := io.normalTagWrite.bits.data
      owner(s)(w) := false.B
    }
  }
  pf.evicted := (fill && owner(fs)(fw) && tags(fs)(fw).valid && age(fs)(fw) =/= 0.U &&
    !existing.orR && !overlap((tags(fs)(fw).tag << setBits) | fs)).asUInt
  // First eligible cycle after fill is age one, in store clock ticks.
  pf.hitAge := (lifetime + 1).U - Mux1H(hits.asBools, age(set(pf.lookup.bits)).toSeq)
  pf.expired := PopCount(expirations)
  pf.invalidated := PopCount(invalidations)
  when(fill) { victim(fs) := (if (ways == 1) 0.U else (fw + 1.U)(wayBits - 1, 0)) }
  when(pf.lookup.fire) { assert(data.io.read.fire) }
  when(fill) { assert(data.io.write.fire) }
}
