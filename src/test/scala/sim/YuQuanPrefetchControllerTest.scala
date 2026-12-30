package OpenMc.sim

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class YuQuanPrefetchControllerTest extends AnyFlatSpec with ChiselSim {
  behavior of "YuQuan AW-envelope end-to-end ingress"

  it should "acknowledge a hint before DDR returns, never write it, and satisfy a later real read" in {
    simulate(new YuQuanPrefetchController(entries = 4, maxInFlight = 2, normalSlots = 8, writeSlots = 8, cacheEntries = 16, cacheWays = 4)) { d =>
      d.io.enable.poke(true.B)
      d.io.backendIdle.poke(true.B)
      d.io.speculative.ready.poke(false.B)
      d.io.up.aw.valid.poke(false.B)
      d.io.up.w.valid.poke(false.B)
      d.io.up.b.ready.poke(true.B)
      d.io.up.ar.valid.poke(false.B)
      d.io.up.r.ready.poke(false.B)
      d.io.down.aw.ready.poke(true.B)
      d.io.down.w.ready.poke(true.B)
      d.io.down.b.valid.poke(false.B)
      d.io.down.ar.ready.poke(false.B)
      d.io.down.r.valid.poke(false.B)

      d.io.up.aw.bits.id.poke(9.U)
      d.io.up.aw.bits.addr.poke("h80001000".U)
      d.io.up.aw.bits.len.poke(0.U)
      d.io.up.aw.bits.size.poke(5.U)
      d.io.up.aw.bits.burst.poke(1.U)
      d.io.up.aw.bits.user.poke(1.U)
      d.io.up.aw.bits.qos.poke(0.U)
      d.io.up.aw.valid.poke(true.B)
      d.io.down.aw.valid.expect(false.B)
      d.io.up.aw.ready.expect(true.B)
      d.clock.step()
      d.io.up.aw.valid.poke(false.B)
      d.io.up.w.bits.data.poke(0.U)
      d.io.up.w.bits.strb.poke(0.U)
      d.io.up.w.bits.last.poke(true.B)
      d.io.up.w.bits.user.poke(0.U)
      d.io.up.w.valid.poke(true.B)
      d.io.up.w.ready.expect(true.B)
      d.io.down.w.valid.expect(false.B)
      d.clock.step()
      d.io.up.w.valid.poke(false.B)
      var ticks = 0
      while (!d.io.up.b.valid.peek().litToBoolean && ticks < 20) { d.clock.step(); ticks += 1 }
      d.io.up.b.valid.expect(true.B)
      d.io.up.b.bits.id.expect(9.U)
      d.io.up.b.bits.resp.expect(0.U)
      d.io.up.r.valid.expect(false.B)
      d.clock.step()
      ticks = 0
      while (!d.io.speculative.valid.peek().litToBoolean && ticks < 20) { d.clock.step(); ticks += 1 }
      d.io.speculative.valid.expect(true.B)
      d.io.speculative.bits.addr.expect("h80001000".U)
      val token = d.io.speculative.bits.id.peek().litValue
      assert(token.testBit(17))
      d.io.speculative.ready.poke(true.B)
      d.clock.step()
      d.io.speculative.ready.poke(false.B)
      d.io.down.r.bits.id.poke(token.U)
      d.io.down.r.bits.user.poke(0.U)
      d.io.down.r.bits.resp.poke(0.U)
      d.io.down.r.valid.poke(true.B)
      d.io.down.r.bits.data.poke(101.U)
      d.io.down.r.bits.last.poke(false.B)
      d.clock.step()
      d.io.down.r.bits.data.poke(202.U)
      d.io.down.r.bits.last.poke(true.B)
      d.clock.step()
      d.io.down.r.valid.poke(false.B)
      d.io.up.r.valid.expect(false.B)
      d.io.up.ar.bits.id.poke(5.U)
      d.io.up.ar.bits.addr.poke("h80001000".U)
      d.io.up.ar.bits.len.poke(1.U)
      d.io.up.ar.bits.size.poke(5.U)
      d.io.up.ar.bits.burst.poke(1.U)
      d.io.up.ar.bits.user.poke(0.U)
      d.io.up.ar.bits.qos.poke(0.U)
      d.io.up.ar.valid.poke(true.B)
      d.io.up.ar.ready.expect(true.B)
      d.clock.step()
      d.io.up.ar.valid.poke(false.B)
      d.io.up.r.ready.poke(true.B)
      for ((value, beat) <- Seq(101, 202).zipWithIndex) {
        ticks = 0
        while (!d.io.up.r.valid.peek().litToBoolean && ticks < 20) { d.clock.step(); ticks += 1 }
        d.io.up.r.valid.expect(true.B)
        d.io.up.r.bits.id.expect(5.U)
        d.io.up.r.bits.data.expect(value.U)
        d.io.up.r.bits.last.expect((beat == 1).B)
        d.clock.step()
      }
      d.io.down.aw.valid.expect(false.B)
      d.io.down.w.valid.expect(false.B)
      d.io.down.ar.valid.expect(false.B)
    }
  }
  it should "finish busy-controller hint envelopes without admitting DDR work or waiting for backend ready" in {
    simulate(new YuQuanPrefetchController(entries = 4, maxInFlight = 1, normalSlots = 8,
      writeSlots = 8, cacheEntries = 16, cacheWays = 4)) { d =>
      d.io.enable.poke(true.B)
      d.io.backendIdle.poke(false.B)
      d.io.speculative.ready.poke(false.B)
      d.io.up.aw.valid.poke(false.B); d.io.up.w.valid.poke(false.B)
      d.io.up.ar.valid.poke(false.B); d.io.up.r.ready.poke(true.B)
      d.io.up.b.ready.poke(true.B)
      d.io.down.aw.ready.poke(false.B); d.io.down.w.ready.poke(false.B)
      d.io.down.ar.ready.poke(false.B)
      d.io.down.b.valid.poke(false.B); d.io.down.r.valid.poke(false.B)
      var received = BigInt(0); var dropped = BigInt(0); var cycles = 0
      def tick(): Unit = {
        received += d.io.events.received.peek().litValue
        dropped += d.io.events.rejectBackendBusy.peek().litValue
        d.io.events.admitted.expect(0.U)
        d.io.events.issued.expect(0.U)
        d.io.speculative.valid.expect(false.B)
        d.io.down.aw.valid.expect(false.B); d.io.down.w.valid.expect(false.B)
        d.io.down.ar.valid.expect(false.B)
        cycles += 1; d.clock.step()
      }
      for (n <- 0 until 16) {
        d.io.up.aw.bits.id.poke((n % 4).U)
        d.io.up.aw.bits.addr.poke((BigInt("80001000", 16) + n * 64).U)
        d.io.up.aw.bits.len.poke(0.U); d.io.up.aw.bits.size.poke(5.U)
        d.io.up.aw.bits.burst.poke(1.U); d.io.up.aw.bits.user.poke(1.U)
        d.io.up.aw.bits.qos.poke(0.U)
        d.io.up.aw.valid.poke(true.B)
        d.io.up.aw.ready.expect(true.B); tick()
        d.io.up.aw.valid.poke(false.B)
        d.io.up.w.bits.data.poke(0.U); d.io.up.w.bits.strb.poke(0.U)
        d.io.up.w.bits.last.poke(true.B); d.io.up.w.bits.user.poke(0.U)
        d.io.up.w.valid.poke(true.B)
        d.io.up.w.ready.expect(true.B); tick()
        d.io.up.w.valid.poke(false.B)
        var waitB = 0
        while (!d.io.up.b.valid.peek().litToBoolean && waitB < 10) { tick(); waitB += 1 }
        d.io.up.b.valid.expect(true.B)
        d.io.up.b.bits.id.expect((n % 4).U)
        d.io.up.b.bits.resp.expect(0.U)
        tick()
      }
      assert(received == 16 && dropped == 16)
      println(s"IDLE_ENVELOPE,received=$received,rejectBackendBusy=$dropped,admitted=0,backend_ar=0,backend_ready=false,cycles=$cycles")
    }
  }

}
