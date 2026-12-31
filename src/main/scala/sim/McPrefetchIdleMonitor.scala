/***************************************************************************************
 * Copyright (c) 2026 Beijing Institute of Open Source Chip (BOSC)
 * Copyright (c) 2026 Institute of Computing Technology, Chinese Academy of Sciences (ICT, CAS)
 * YuQuan is licensed under Mulan PSL v2.
 * You may obtain a copy at http://license.coscl.org.cn/MulanPSL2
 ***************************************************************************************/
package OpenMc.sim

import chisel3._
import chisel3.util._
import OpenMc.{AXI_PARAM, BUNDLE_PARAM}

/** Observation only, in the MC domain. B is intentionally not an input: the
  * native AXI frontend can acknowledge before the physical write is scheduled.
  * In cache-bypass mode each accepted AW generates ceil(beats / merge) native
  * 512-bit writes, matching osmc_axi_write_burst_clip (including its narrow-size
  * behavior). Non-bypass operation never receives speculative permission.
  */
class McPrefetchIdleMonitor extends Module {
  private val merge = BUNDLE_PARAM.DATA_WIDTH / AXI_PARAM.AXI_DATAW
  require(merge > 0 && isPow2(merge))
  val io = IO(new Bundle {
    val ar = Input(Bool())
    val rlast = Input(Bool())
    val aw = Flipped(Valid(UInt(AXI_PARAM.AXI_LENW.W)))
    val physicalWrite = Input(Bool())
    val recoveryCycles = Input(UInt(16.W))
    val maintenanceIdle = Input(Bool())
    val bypass = Input(Bool())
    val idle = Output(Bool())
    val writesClear = Output(Bool())
    val unsafe = Output(Bool())
    val readPending = Output(UInt(32.W))
    val writePending = Output(UInt(32.W))
  })
  val reads = RegInit(0.U(32.W))
  val writes = RegInit(0.U(32.W))
  val recovery = RegInit(0.U(16.W))
  val unsafe = RegInit(false.B)
  // An observation must never turn a legal ordinary transaction into a fatal
  // assertion (e.g. cache writeback mode). Fail closed for speculation instead.
  when((io.rlast && reads === 0.U && !io.ar) ||
    (io.physicalWrite && writes === 0.U && !io.aw.valid)) { unsafe := true.B }
  io.unsafe := unsafe
  val addedWrites = (io.aw.bits +& merge.U) >> log2Ceil(merge)
  when(io.ar || io.rlast) {
    reads := reads + io.ar.asUInt - (io.rlast && (reads =/= 0.U || io.ar)).asUInt
  }
  when(io.aw.valid || io.physicalWrite) {
    writes := writes + Mux(io.aw.valid, addedWrites, 0.U) -
      (io.physicalWrite && (writes =/= 0.U || io.aw.valid)).asUInt
  }
  when(io.physicalWrite) { recovery := io.recoveryCycles }
    .elsewhen(recovery =/= 0.U) { recovery := recovery - 1.U }
  io.readPending := reads
  io.writePending := writes
  io.writesClear := !unsafe && io.bypass && writes === 0.U && recovery === 0.U &&
    !io.aw.valid && !io.physicalWrite
  io.idle := !unsafe && io.bypass && io.maintenanceIdle && reads === 0.U && writes === 0.U &&
    recovery === 0.U && !io.ar && !io.aw.valid && !io.physicalWrite
}
