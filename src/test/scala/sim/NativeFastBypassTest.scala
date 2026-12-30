package OpenMc.sim

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec
import OpenMc.{NativeCachePrefetchPort, SharedNativeCacheArray}

/** Actual external-store configuration, including a busy native data port. */
class NativeFastBypassHarness extends Module {
  val io = IO(new Bundle {
    val enable = Input(Bool())
    val busyData = Input(Bool())
    val backendIdle = Input(Bool())
    val speculativeReady = Input(Bool())
    val up = new YuQuanAxiIO
    val down = Flipped(new YuQuanAxiIO)
  })
  val c = Module(new YuQuanPrefetchController(entries = 4, maxInFlight = 2,
    normalSlots = 8, writeSlots = 8, externalNativeStore = true))
  val a = Module(new SharedNativeCacheArray(4, 4, 1000))
  c.io.up <> io.up
  io.down <> c.io.down
  c.io.enable := io.enable
  c.io.backendIdle := io.backendIdle
  c.io.speculative.ready := io.speculativeReady
  a.io.prefetch <> c.io.nativeStore.get
  a.io.normalTagRead.valid := false.B
  a.io.normalTagRead.bits := 0.U
  a.io.normalTagWrite.valid := false.B
  a.io.normalTagWrite.bits := 0.U.asTypeOf(a.io.normalTagWrite.bits)
  a.io.normalDataRead.valid := io.busyData
  a.io.normalDataRead.bits := 0.U
  a.io.normalDataWrite.valid := false.B
  a.io.normalDataWrite.bits := 0.U.asTypeOf(a.io.normalDataWrite.bits)
}

class NativeFastBypassTest extends AnyFlatSpec with ChiselSim {
  behavior of "native-cache exact miss bypass"
  it should "preserve same-cycle ordinary AR and R under random downstream stalls and busy SRAM" in {
    simulate(new NativeFastBypassHarness) { d =>
      d.io.backendIdle.poke(false.B)
      d.io.speculativeReady.poke(false.B)
      d.io.up.aw.valid.poke(false.B)
      d.io.up.aw.bits.id.poke(0.U)
      d.io.up.aw.bits.addr.poke(0.U)
      d.io.up.aw.bits.len.poke(0.U)
      d.io.up.aw.bits.size.poke(5.U)
      d.io.up.aw.bits.burst.poke(1.U)
      d.io.up.aw.bits.user.poke(0.U)
      d.io.up.aw.bits.qos.poke(0.U)
      d.io.up.w.valid.poke(false.B)
      d.io.up.w.bits.data.poke(0.U)
      d.io.up.w.bits.user.poke(0.U)
      d.io.up.w.bits.strb.poke(0.U)
      d.io.up.w.bits.last.poke(true.B)
      d.io.up.b.ready.poke(true.B)
      d.io.down.aw.ready.poke(true.B)
      d.io.down.w.ready.poke(true.B)
      d.io.down.b.valid.poke(false.B)
      d.io.down.b.bits.id.poke(0.U)
      d.io.down.b.bits.resp.poke(0.U)
      d.io.down.b.bits.user.poke(0.U)
      d.io.up.ar.valid.poke(false.B)
      d.io.up.ar.bits.id.poke(1.U)
      d.io.up.ar.bits.addr.poke("h80001000".U)
      d.io.up.ar.bits.len.poke(1.U)
      d.io.up.ar.bits.size.poke(5.U)
      d.io.up.ar.bits.burst.poke(1.U)
      d.io.up.ar.bits.user.poke(0.U)
      d.io.up.ar.bits.qos.poke(0.U)
      d.io.down.r.valid.poke(false.B)
      d.io.down.r.bits.id.poke(1.U)
      d.io.down.r.bits.data.poke(77.U)
      d.io.down.r.bits.resp.poke(0.U)
      d.io.down.r.bits.last.poke(true.B)
      d.io.down.r.bits.user.poke(0.U)
      val rng = new scala.util.Random(31)
      for (i <- 0 until 200) {
        val offer = rng.nextBoolean()
        val ready = rng.nextBoolean()
        val response = rng.nextBoolean()
        val rready = rng.nextBoolean()
        d.io.enable.poke((i % 3 != 0).B)
        d.io.busyData.poke((i % 2 == 0).B)
        d.io.up.ar.valid.poke(offer.B)
        d.io.down.ar.ready.poke(ready.B)
        d.io.up.ar.ready.expect(ready.B)
        d.io.down.ar.valid.expect(offer.B)
        d.io.down.ar.bits.addr.expect("h80001000".U)
        // R requires an accepted request. Use same-cycle AR/R only when accepted;
        // otherwise keep this test on combinational transparency without clocking
        // an impossible unmatched response into the request ledger.
        d.io.down.r.valid.poke((response && offer && ready).B)
        d.io.up.r.ready.poke(rready.B)
        d.io.up.r.valid.expect((response && offer && ready).B)
        d.io.down.r.ready.expect(rready.B)
        // Check each stimulus combinationally. Dedicated existing A/B regressions
        // exercise complete legal multi-cycle streams and ordinary hold routing.
      }
    }
  }
}
