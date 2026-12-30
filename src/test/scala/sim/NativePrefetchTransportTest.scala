package OpenMc.sim

import chisel3._
import chisel3.util._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec
import OpenMc.{SharedNativeCacheArray, NativeCachePrefetchPort}

/** Same low-level latch semantics as the integration's utility.ClockGate. */
class NativeTestClockGate extends BlackBox with HasBlackBoxInline {
  val io = IO(new Bundle {
    val CK = Input(Clock())
    val E = Input(Bool())
    val Q = Output(Clock())
  })
  setInline("NativeTestClockGate.sv", """
    module NativeTestClockGate(input CK, input E, output Q);
      reg enabled;
      always_latch if (!CK) enabled = E;
      assign Q = CK & enabled;
    endmodule
  """)
}

class NativePrefetchTransportHarness extends Module {
  val io = IO(new Bundle {
    val tick = Input(Bool())
    val store = new NativeCachePrefetchPort
    val discarded = Output(Bool())
  })
  val router = Module(new DualNativePrefetchRouter)
  router.io.up <> io.store
  io.discarded := router.io.discardedFill
  for (ch <- 0 until 2) {
    val bridge = Module(new NativePrefetchClockBridge)
    bridge.io.tick := io.tick
    bridge.io.up <> router.io.channel(ch)
    // Model the production glitch-free gate, not a combinational AND whose
    // enable poke while CLK is high would create an extra, unpaired MC edge.
    val gate = Module(new NativeTestClockGate)
    gate.io.CK := clock
    gate.io.E := reset.asBool || io.tick
    val array = withClock(gate.io.Q) {
      Module(new SharedNativeCacheArray(4, 4, 1000))
    }
    array.io.prefetch <> bridge.io.down
    array.io.normalTagRead.valid := false.B
    array.io.normalTagRead.bits := 0.U
    array.io.normalTagWrite.valid := false.B
    array.io.normalTagWrite.bits := 0.U.asTypeOf(array.io.normalTagWrite.bits)
    array.io.normalDataRead.valid := false.B
    array.io.normalDataRead.bits := 0.U
    array.io.normalDataWrite.valid := false.B
    array.io.normalDataWrite.bits := 0.U.asTypeOf(array.io.normalDataWrite.bits)
  }
}

class NativePrefetchTransportTest extends AnyFlatSpec with ChiselSim {
  private def init(d: NativePrefetchTransportHarness): Unit = {
    d.io.tick.poke(true.B)
    d.io.store.enable.poke(true.B)
    d.io.store.lookup.valid.poke(false.B)
    d.io.store.lookup.bits.poke(0.U)
    d.io.store.probeLine.poke(0.U)
    d.io.store.response.ready.poke(false.B)
    d.io.store.fill.valid.poke(false.B)
    d.io.store.fill.bits.line.poke(0.U)
    d.io.store.fill.bits.data.poke(0.U)
    d.io.store.invalidate.valid.poke(false.B)
    d.io.store.invalidate.bits.firstLine.poke(0.U)
    d.io.store.invalidate.bits.lastLine.poke(0.U)
    d.clock.step(2)
  }
  private def fill(d: NativePrefetchTransportHarness, line: Int, data: Int): Unit = {
    d.io.store.fill.valid.poke(true.B)
    d.io.store.fill.bits.line.poke(line.U)
    d.io.store.fill.bits.data.poke(data.U)
    d.io.store.fill.ready.expect(true.B)
    d.clock.step()
    d.io.store.fill.valid.poke(false.B)
    d.clock.step(3)
    d.io.store.probeLine.poke(line.U)
    d.io.store.probeHit.expect(true.B)
  }
  behavior of "native-cache transport across synchronous gated MC clocks"
  it should "route both channels without address aliases and hold data until an enabled handshake" in {
    simulate(new NativePrefetchTransportHarness) { d =>
      init(d)
      fill(d, 8, 108)
      fill(d, 9, 109)
      for ((line, data) <- Seq((8,108), (9,109))) {
        d.io.tick.poke(false.B)
        d.clock.step()
        d.io.store.lookup.bits.poke(line.U)
        d.io.store.lookup.valid.poke(true.B)
        d.io.store.hit.expect(true.B)
        d.io.store.hit.expect(true.B)
        d.io.store.lookup.ready.expect(false.B)
        d.clock.step(3)
        println(s"CLOCK_PROBE,line=$line,before_enable_hit=${d.io.store.hit.peek().litValue},before_enable_ready=${d.io.store.lookup.ready.peek().litValue},before_enable_resp=${d.io.store.response.valid.peek().litValue}")
        d.io.tick.poke(true.B)
        println(s"CLOCK_PROBE,line=$line,enabled_hit=${d.io.store.hit.peek().litValue},enabled_ready=${d.io.store.lookup.ready.peek().litValue},enabled_resp=${d.io.store.response.valid.peek().litValue}")
        d.io.store.lookup.ready.expect(true.B)
        d.clock.step()
        d.io.store.lookup.valid.poke(false.B)
        d.clock.step(2)
        d.io.store.response.valid.expect(true.B)
        d.io.store.response.bits.expect(data.U)
        d.io.tick.poke(false.B)
        d.io.store.response.ready.poke(true.B)
        d.io.store.response.valid.expect(false.B)
        d.clock.step(3)
        d.io.tick.poke(true.B)
        d.io.store.response.valid.expect(true.B)
        d.io.store.response.bits.expect(data.U)
        d.clock.step()
        d.io.store.response.ready.poke(false.B)
      }
    }
  }
  it should "remember write invalidations between MC edges and cancel queued pre-write fills" in {
    simulate(new NativePrefetchTransportHarness) { d =>
      init(d)
      fill(d, 8, 108)
      d.io.tick.poke(false.B)
      d.io.store.fill.valid.poke(true.B)
      d.io.store.fill.bits.line.poke(12.U)
      d.io.store.fill.bits.data.poke(112.U)
      d.clock.step()
      d.io.store.fill.valid.poke(false.B)
      d.io.store.invalidate.valid.poke(true.B)
      d.io.store.invalidate.bits.firstLine.poke(8.U)
      d.io.store.invalidate.bits.lastLine.poke(12.U)
      d.io.store.probeLine.poke(8.U)
      d.io.store.probeHit.expect(false.B)
      d.io.discarded.expect(true.B)
      d.clock.step()
      d.io.store.invalidate.valid.poke(false.B)
      d.io.store.probeHit.expect(false.B)
      d.clock.step(3)
      d.io.tick.poke(true.B)
      d.clock.step(3)
      d.io.store.probeHit.expect(false.B)
      d.io.store.probeLine.poke(12.U)
      d.io.store.probeHit.expect(false.B)
    }
  }
}
