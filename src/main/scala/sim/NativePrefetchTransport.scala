package OpenMc.sim

import chisel3._
import chisel3.util._
import OpenMc.NativeCachePrefetchPort

/** Root-to-gated-MC metadata/data handshake. Queries do not wait for a clock
  * edge. State-changing operations transfer only on the common enabled edge.
  * Invalidation pulses are immediately visible and coalesced until consumed;
  * no ordinary write is ever stalled by a full invalidation queue.
  */
class NativePrefetchClockBridge extends Module {
  val io = IO(new Bundle {
    val tick = Input(Bool())
    val up = new NativeCachePrefetchPort
    val down = Flipped(new NativeCachePrefetchPort)
  })
  val pending = RegInit(false.B)
  val first = Reg(UInt(io.up.invalidate.bits.firstLine.getWidth.W))
  val last = Reg(UInt(io.up.invalidate.bits.lastLine.getWidth.W))
  val incoming = io.up.invalidate.valid || !io.up.enable
  val incomingFirst = Mux(io.up.enable, io.up.invalidate.bits.firstLine, 0.U)
  val incomingLast = Mux(io.up.enable, io.up.invalidate.bits.lastLine, Fill(last.getWidth, 1.U))
  val combinedFirst = Mux(pending && incoming, Mux(first < incomingFirst, first, incomingFirst),
    Mux(pending, first, incomingFirst))
  val combinedLast = Mux(pending && incoming, Mux(last > incomingLast, last, incomingLast),
    Mux(pending, last, incomingLast))
  io.down.invalidate.valid := pending || incoming
  io.down.invalidate.bits.firstLine := combinedFirst
  io.down.invalidate.bits.lastLine := combinedLast
  when(io.tick) { pending := false.B }
    .elsewhen(incoming) { pending := true.B; first := combinedFirst; last := combinedLast }
  io.down.enable := io.up.enable
  io.down.probeLine := io.up.probeLine
  io.up.probeHit := io.down.probeHit
  io.down.lookup.bits := io.up.lookup.bits
  io.down.lookup.valid := io.up.lookup.valid && io.tick
  io.up.lookup.ready := io.down.lookup.ready && io.tick
  io.up.hit := io.down.hit
  io.down.fill.bits := io.up.fill.bits
  io.down.fill.valid := io.up.fill.valid && io.tick
  io.up.fill.ready := io.down.fill.ready && io.tick
  io.up.response.bits := io.down.response.bits
  io.up.response.valid := io.down.response.valid && io.tick
  io.down.response.ready := io.up.response.ready && io.tick
  io.up.evicted := Mux(io.tick, io.down.evicted, 0.U)
  io.up.hitAge := io.down.hitAge
  io.up.expired := Mux(io.tick, io.down.expired, 0.U)
  io.up.invalidated := Mux(io.tick, io.down.invalidated, 0.U)
}

/** A bounded transfer queue, not a resident data cache. External line bit zero
  * selects the channel and is removed for that channel's native tag/data index.
  */
class DualNativePrefetchRouter extends Module {
  val io = IO(new Bundle {
    val up = new NativeCachePrefetchPort
    val channel = Vec(2, Flipped(new NativeCachePrefetchPort))
    val discardedFill = Output(Bool())
  })
  val epoch = RegInit(0.U(32.W))
  val invalidate = io.up.invalidate.valid || !io.up.enable
  when(invalidate) { epoch := epoch + 1.U }
  class FillTransfer extends Bundle {
    val line = UInt(io.up.fill.bits.line.getWidth.W)
    val data = UInt(512.W)
    val epoch = UInt(32.W)
  }
  val transfers = Module(new Queue(new FillTransfer, 2))
  transfers.io.enq.valid := io.up.fill.valid
  transfers.io.enq.bits.line := io.up.fill.bits.line
  transfers.io.enq.bits.data := io.up.fill.bits.data
  transfers.io.enq.bits.epoch := epoch
  io.up.fill.ready := transfers.io.enq.ready
  val fresh = transfers.io.deq.bits.epoch === epoch && !invalidate
  val fillChannel = transfers.io.deq.bits.line(0)
  val lookupChannel = io.up.lookup.bits(0)
  val probeChannel = io.up.probeLine(0)
  val responseChannel = RegEnable(lookupChannel, io.up.lookup.fire)
  for (ch <- 0 until 2) {
    val c = io.channel(ch)
    c.enable := io.up.enable
    c.probeLine := io.up.probeLine >> 1
    c.lookup.bits := io.up.lookup.bits >> 1
    c.lookup.valid := io.up.lookup.valid && lookupChannel === ch.U
    c.fill.valid := transfers.io.deq.valid && fresh && fillChannel === ch.U
    c.fill.bits.line := transfers.io.deq.bits.line >> 1
    c.fill.bits.data := transfers.io.deq.bits.data
    // Coalescing can invalidate one extra line in the other channel, never miss a conflict.
    c.invalidate.valid := io.up.invalidate.valid
    c.invalidate.bits.firstLine := io.up.invalidate.bits.firstLine >> 1
    c.invalidate.bits.lastLine := io.up.invalidate.bits.lastLine >> 1
    c.response.ready := io.up.response.ready && responseChannel === ch.U
  }
  transfers.io.deq.ready := !fresh || VecInit(io.channel.map(_.fill.ready))(fillChannel)
  io.discardedFill := transfers.io.deq.fire && !fresh
  io.up.hit := VecInit(io.channel.map(_.hit))(lookupChannel)
  io.up.lookup.ready := VecInit(io.channel.map(_.lookup.ready))(lookupChannel)
  io.up.probeHit := VecInit(io.channel.map(_.probeHit))(probeChannel)
  io.up.response.valid := VecInit(io.channel.map(_.response.valid))(responseChannel)
  io.up.response.bits := VecInit(io.channel.map(_.response.bits))(responseChannel)
  io.up.evicted := io.channel.map(_.evicted).reduce(_ +& _)
  io.up.hitAge := VecInit(io.channel.map(_.hitAge))(lookupChannel)
  io.up.expired := io.channel.map(_.expired).reduce(_ +& _)
  io.up.invalidated := io.channel.map(_.invalidated).reduce(_ +& _)
}
