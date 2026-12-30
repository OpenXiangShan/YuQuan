/***************************************************************************************
* Copyright (c) 2021-2026 Beijing Institute of Open Source Chip (BOSC)
* Copyright (c) 2020-2026 Institute of Computing Technology, Chinese Academy of Sciences (ICT，CAS)
* 
* YuQuan is licensed under Mulan PSL v2.
* You can use this software according to the terms and conditions of the Mulan PSL v2.
* You may obtain a copy of Mulan PSL v2 at:
*          http://license.coscl.org.cn/MulanPSL2
*
* THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND,
* EITHER EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO NON-INFRINGEMENT,
* MERCHANTABILITY OR FIT FOR A PARTICULAR PURPOSE.
*   
* See the Mulan PSL v2 for more details.
***************************************************************************************/
package OpenMc

import chisel3._
import chisel3.util._
import OpenMc.sim.PrefetchWriteRange

/** Clean, consume-on-hit cache of completed prefetches, not a write-back cache.
  * The data resides in the native synchronous SRAM, not a register Vec.
  * A fill always owns the single SRAM port; accepted lookups snapshot their
  * result before a later replacement/invalidation can affect it.
  */
class NativePrefetchStore(entries: Int = 4096, ways: Int = 4, lifetime: Int = 4095) extends Module {
  require(entries >= ways && isPow2(entries) && isPow2(ways) && lifetime > 0)
  private val sets = entries / ways
  private val setBits = log2Ceil(sets)
  private val wayBits = log2Ceil(ways).max(1)
  private val lineBits = BUNDLE_PARAM.ADDR_WIDTH - 6
  private val tagBits = lineBits - setBits
  require(tagBits > 0)
  val io = IO(new NativeCachePrefetchPort)
  io.fill.ready := true.B
  private def setOf(line: UInt): UInt = if (sets == 1) 0.U else line(setBits - 1, 0)
  private def tagOf(line: UInt): UInt = line >> setBits
  val valid = RegInit(VecInit(Seq.fill(sets)(VecInit(Seq.fill(ways)(false.B)))))
  val tags = Reg(Vec(sets, Vec(ways, UInt(tagBits.W))))
  val age = Reg(Vec(sets, Vec(ways, UInt(log2Ceil(lifetime + 1).W))))
  val victimWay = RegInit(VecInit(Seq.fill(sets)(0.U(wayBits.W))))
  private def overlap(line: UInt): Bool = io.invalidate.valid &&
    line >= io.invalidate.bits.firstLine && line <= io.invalidate.bits.lastLine
  private def matches(line: UInt): Vec[Bool] = VecInit((0 until ways).map(w =>
    io.enable && valid(setOf(line))(w) && age(setOf(line))(w) =/= 0.U &&
      tags(setOf(line))(w) === tagOf(line) && !overlap(line)))
  val hits = matches(io.lookup.bits)
  io.hit := hits.asUInt.orR
  io.probeHit := matches(io.probeLine).asUInt.orR

  val dataArray = Module(new NativeCacheDataArray(sets, ways))
  val responseValid = RegInit(false.B)
  val responseData = Reg(UInt(512.W))
  val pendingRead = RegNext(io.lookup.fire, false.B)
  val readWay = RegEnable(PriorityEncoder(hits), io.lookup.fire)
  val readWayIndex = if (ways == 1) 0.U(0.W) else readWay
  io.lookup.ready := io.hit && !pendingRead && !responseValid && !io.fill.valid
  dataArray.io.read.valid := io.lookup.valid && io.lookup.ready
  dataArray.io.read.bits := setOf(io.lookup.bits)
  when(io.lookup.fire) { assert(dataArray.io.read.ready) }
  when(pendingRead) {
    responseData := dataArray.io.data(readWayIndex)
    responseValid := true.B
  }.elsewhen(io.response.fire) { responseValid := false.B }
  io.response.valid := responseValid
  io.response.bits := responseData

  val fillSet = setOf(io.fill.bits.line)
  val fillGood = io.fill.valid && io.enable && !overlap(io.fill.bits.line)
  val freeWays = VecInit((0 until ways).map(w =>
    !valid(fillSet)(w) || age(fillSet)(w) === 0.U ||
      overlap((tags(fillSet)(w) << setBits) | fillSet)))
  val existing = matches(io.fill.bits.line)
  val fillWay = if (ways == 1) 0.U(0.W) else Mux(existing.asUInt.orR, PriorityEncoder(existing),
    Mux(freeWays.asUInt.orR, PriorityEncoder(freeWays), victimWay(fillSet)))
  dataArray.io.write.valid := fillGood
  dataArray.io.write.bits.set := fillSet
  dataArray.io.write.bits.waymask := UIntToOH(fillWay, ways)
  dataArray.io.write.bits.data := io.fill.bits.data
  when(fillGood) { assert(dataArray.io.write.ready) }
  io.evicted := (fillGood && valid(fillSet)(fillWay) &&
    age(fillSet)(fillWay) =/= 0.U && !existing.asUInt.orR &&
    !overlap((tags(fillSet)(fillWay) << setBits) | fillSet)).asUInt

  val expirations = Wire(Vec(entries, Bool()))
  val invalidations = Wire(Vec(entries, Bool()))
  for (s <- 0 until sets; w <- 0 until ways) {
    val slot = s * ways + w
    val line = (tags(s)(w) << setBits) | s.U
    expirations(slot) := valid(s)(w) && (age(s)(w) === 0.U || !io.enable)
    invalidations(slot) := valid(s)(w) && overlap(line) && !expirations(slot)
    when(valid(s)(w) && age(s)(w) =/= 0.U) { age(s)(w) := age(s)(w) - 1.U }
    when(expirations(slot) || invalidations(slot)) { valid(s)(w) := false.B }
  }
  // First eligible cycle after fill is age one, in store clock ticks.
  io.hitAge := (lifetime + 1).U - Mux1H(hits.toSeq, age(setOf(io.lookup.bits)).toSeq)
  io.expired := PopCount(expirations)
  io.invalidated := PopCount(invalidations)
  when(io.lookup.fire) {
    valid(setOf(io.lookup.bits))(PriorityEncoder(hits)) := false.B
  }
  when(fillGood) {
    valid(fillSet)(fillWay) := true.B
    tags(fillSet)(fillWay) := tagOf(io.fill.bits.line)
    age(fillSet)(fillWay) := lifetime.U
    victimWay(fillSet) := (if (ways == 1) 0.U else (fillWay + 1.U)(wayBits - 1, 0))
  }
}
