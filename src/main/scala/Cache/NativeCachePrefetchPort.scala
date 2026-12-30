package OpenMc

import chisel3._
import chisel3.util._
import OpenMc.sim.PrefetchWriteRange

/** Server-facing completed-prefetch interface. Only an exact hit may wait for
  * the data port; hit/probeHit never depend on data-port availability.
  */
class NativeCachePrefetchPort extends Bundle {
  val enable = Input(Bool())
  val probeLine = Input(UInt((BUNDLE_PARAM.ADDR_WIDTH - 6).W))
  val probeHit = Output(Bool())
  val lookup = Flipped(Decoupled(UInt((BUNDLE_PARAM.ADDR_WIDTH - 6).W)))
  val hit = Output(Bool())
  val response = Decoupled(UInt(512.W))
  val fill = Flipped(Decoupled(new Bundle {
    val line = UInt((BUNDLE_PARAM.ADDR_WIDTH - 6).W)
    val data = UInt(512.W)
  }))
  val invalidate = Flipped(Valid(new PrefetchWriteRange))
  val evicted = Output(UInt(16.W))
  val hitAge = Output(UInt(32.W))
  val expired = Output(UInt(16.W))
  val invalidated = Output(UInt(16.W))
}
