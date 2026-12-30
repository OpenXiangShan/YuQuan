package OpenMc.sim

import chisel3._
import chisel3.util._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class YuQuanPrefetchRoutingHarness extends Module {
  val io = IO(new Bundle {
    val up = new YuQuanAxiIO
    val ar = Vec(2, Decoupled(new YuQuanAxiAddrBits))
    val r = Vec(2, Flipped(Decoupled(new YuQuanAxiRBits)))
    val backendIdle = Input(Bool())
    val events = Output(new PrefetchEvents)
    val normalRouteAllocated = Output(Bool())
  })
  val controller = Module(new YuQuanPrefetchController(entries = 4, maxInFlight = 1,
    normalSlots = 8, writeSlots = 8, cacheEntries = 16, cacheWays = 4, externalNativeStore = true))
  val native = Module(new OpenMc.SharedNativeCacheArray(4, 4, 1000))
  native.io.prefetch <> controller.io.nativeStore.get
  native.io.normalTagRead.valid := false.B
  native.io.normalTagRead.bits := 0.U
  native.io.normalTagWrite.valid := false.B
  native.io.normalTagWrite.bits := 0.U.asTypeOf(native.io.normalTagWrite.bits)
  native.io.normalDataRead.valid := false.B
  native.io.normalDataRead.bits := 0.U
  native.io.normalDataWrite.valid := false.B
  native.io.normalDataWrite.bits := 0.U.asTypeOf(native.io.normalDataWrite.bits)
  val reads = Module(new PrefetchReadRouter)
  val responses = Module(new PrefetchResponseRouter)
  val routes = Module(new Queue(Bool(), 8, pipe = false, flow = false))
  controller.io.up <> io.up
  controller.io.enable := true.B
  controller.io.backendIdle := io.backendIdle
  reads.io.normal <> controller.io.down.ar
  reads.io.speculative <> controller.io.speculative
  reads.io.route <> routes.io.enq
  responses.io.route <> routes.io.deq
  responses.io.channel <> io.r
  controller.io.down.r <> responses.io.out
  for (ch <- 0 until 2) {
    val q = Module(new Queue(new YuQuanAxiAddrBits, 8, pipe = false, flow = false))
    q.io.enq <> reads.io.channel(ch)
    io.ar(ch) <> q.io.deq
  }
  controller.io.down.aw.ready := true.B
  controller.io.down.w.ready := true.B
  controller.io.down.b.valid := false.B
  controller.io.down.b.bits := 0.U.asTypeOf(new YuQuanAxiBBits)
  assert(!controller.io.down.aw.valid && !controller.io.down.w.valid,
    "This read integration test must never leak a hint as a write")
  io.events := controller.io.events
  io.normalRouteAllocated := routes.io.enq.fire
}

class YuQuanPrefetchRoutingIntegrationTest extends AnyFlatSpec with ChiselSim {
  behavior of "production prefetch controller plus isolated read/response routers"
  it should "return an unrelated normal read before speculation and later satisfy the bound read" in {
    simulate(new YuQuanPrefetchRoutingHarness) { d =>
      d.io.backendIdle.poke(true.B)
      d.io.up.aw.valid.poke(false.B); d.io.up.w.valid.poke(false.B)
      d.io.up.ar.valid.poke(false.B); d.io.up.b.ready.poke(true.B); d.io.up.r.ready.poke(true.B)
      d.io.ar.foreach(_.ready.poke(false.B))
      d.io.r.foreach { r =>
        r.valid.poke(false.B); r.bits.id.poke(0.U); r.bits.data.poke(0.U)
        r.bits.last.poke(false.B); r.bits.resp.poke(0.U); r.bits.user.poke(0.U)
      }
      var normalRoutes = 0; var issued = BigInt(0); var normalUp = BigInt(0)
      var normalDown = BigInt(0); var binds = BigInt(0)
      def tick(): Unit = {
        if (d.io.normalRouteAllocated.peek().litToBoolean) normalRoutes += 1
        issued += d.io.events.issued.peek().litValue
        normalUp += d.io.events.normalUpAr.peek().litValue
        normalDown += d.io.events.normalDownAr.peek().litValue
        binds += d.io.events.inflightBind.peek().litValue
        d.clock.step()
      }
      def waitAr(ch: Int): BigInt = {
        var n = 0
        while (!d.io.ar(ch).valid.peek().litToBoolean && n < 20) { tick(); n += 1 }
        d.io.ar(ch).valid.expect(true.B)
        val id = d.io.ar(ch).bits.id.peek().litValue
        d.io.ar(ch).ready.poke(true.B); tick(); d.io.ar(ch).ready.poke(false.B)
        id
      }
      def normal(id: Int, addr: BigInt): Unit = {
        d.io.up.ar.bits.id.poke(id.U); d.io.up.ar.bits.addr.poke(addr.U)
        d.io.up.ar.bits.len.poke(1.U); d.io.up.ar.bits.size.poke(5.U)
        d.io.up.ar.bits.burst.poke(1.U); d.io.up.ar.bits.user.poke(0.U); d.io.up.ar.bits.qos.poke(0.U)
        d.io.up.ar.valid.poke(true.B); d.io.up.ar.ready.expect(true.B)
        tick(); d.io.up.ar.valid.poke(false.B)
      }
      def reply(ch: Int, id: BigInt, data: Int, last: Boolean): Unit = {
        val r = d.io.r(ch)
        r.bits.id.poke(id.U); r.bits.data.poke(data.U); r.bits.last.poke(last.B)
        r.valid.poke(true.B)
        r.ready.expect(true.B)
      }
      // Marked AW + W: accepted locally, never sent to the backend as a write.
      d.io.up.aw.bits.id.poke(9.U); d.io.up.aw.bits.addr.poke("h80001000".U)
      d.io.up.aw.bits.len.poke(0.U); d.io.up.aw.bits.size.poke(5.U)
      d.io.up.aw.bits.burst.poke(1.U); d.io.up.aw.bits.user.poke(1.U); d.io.up.aw.bits.qos.poke(0.U)
      d.io.up.aw.valid.poke(true.B); d.io.up.aw.ready.expect(true.B); tick()
      d.io.up.aw.valid.poke(false.B)
      d.io.up.w.bits.data.poke(0.U); d.io.up.w.bits.strb.poke(0.U)
      d.io.up.w.bits.last.poke(true.B); d.io.up.w.bits.user.poke(0.U)
      d.io.up.w.valid.poke(true.B); d.io.up.w.ready.expect(true.B); tick()
      d.io.up.w.valid.poke(false.B)
      val token = waitAr(0)
      assert(token >= PrefetchReadCache.InternalIdBase)
      d.io.backendIdle.poke(false.B)
      assert(normalRoutes == 0)
      d.io.up.r.valid.expect(false.B)
      // A normal read on the other channel finishes before any speculative R.
      normal(7, BigInt("80001040", 16))
      assert(waitAr(1) == 7)
      for ((data, last) <- Seq((101, false), (202, true))) {
        reply(1, 7, data, last)
        d.io.up.r.valid.expect(true.B); d.io.up.r.bits.id.expect(7.U)
        d.io.up.r.bits.data.expect(data.U); d.io.up.r.bits.last.expect(last.B)
        tick()
      }
      d.io.r(1).valid.poke(false.B)
      // Then bind the original line without another normal backend AR.
      normal(8, BigInt("80001000", 16))
      d.io.ar.foreach(_.valid.expect(false.B))
      reply(0, token, 303, last = false); tick()
      reply(0, token, 404, last = true); tick()
      d.io.r(0).valid.poke(false.B)
      for ((data, last) <- Seq((303, false), (404, true))) {
        d.io.up.r.valid.expect(true.B); d.io.up.r.bits.id.expect(8.U)
        d.io.up.r.bits.data.expect(data.U); d.io.up.r.bits.last.expect(last.B)
        tick()
      }
      assert(normalRoutes == 1 && issued == 1 && normalUp == 2 && normalDown == 1 && binds == 1)
      println("IDLE_INTEGRATION,normal_before_spec_return=true,normal_data=PASS,bound_data=PASS,spec_normal_route_entries=0,normal_routes=1")
    }
  }
  it should "serve a completed native-cache hit while an unrelated miss still reaches the ordinary router" in {
    simulate(new YuQuanPrefetchRoutingHarness) { d =>
      d.io.backendIdle.poke(true.B)
      d.io.up.aw.valid.poke(false.B)
      d.io.up.w.valid.poke(false.B)
      d.io.up.ar.valid.poke(false.B)
      d.io.up.b.ready.poke(true.B)
      d.io.up.r.ready.poke(false.B)
      d.io.ar.foreach(_.ready.poke(false.B))
      d.io.r.foreach { r =>
        r.valid.poke(false.B)
        r.bits.id.poke(0.U); r.bits.data.poke(0.U); r.bits.last.poke(false.B)
        r.bits.resp.poke(0.U); r.bits.user.poke(0.U)
      }
      d.io.up.aw.bits.id.poke(9.U)
      d.io.up.aw.bits.addr.poke("h80001000".U)
      d.io.up.aw.bits.len.poke(0.U); d.io.up.aw.bits.size.poke(5.U)
      d.io.up.aw.bits.burst.poke(1.U); d.io.up.aw.bits.user.poke(1.U); d.io.up.aw.bits.qos.poke(0.U)
      d.io.up.aw.valid.poke(true.B)
      d.io.up.aw.ready.expect(true.B)
      d.clock.step()
      d.io.up.aw.valid.poke(false.B)
      d.io.up.w.bits.data.poke(0.U); d.io.up.w.bits.strb.poke(0.U)
      d.io.up.w.bits.last.poke(true.B); d.io.up.w.bits.user.poke(0.U)
      d.io.up.w.valid.poke(true.B)
      d.clock.step()
      d.io.up.w.valid.poke(false.B)
      var wait = 0
      while (!d.io.ar(0).valid.peek().litToBoolean && wait < 30) { d.clock.step(); wait += 1 }
      d.io.ar(0).valid.expect(true.B)
      val token = d.io.ar(0).bits.id.peek().litValue
      assert(token >= PrefetchReadCache.InternalIdBase)
      d.io.ar(0).ready.poke(true.B)
      d.clock.step()
      d.io.ar(0).ready.poke(false.B)
      d.io.backendIdle.poke(false.B)
      for ((value, last) <- Seq((501, false), (502, true))) {
        d.io.r(0).valid.poke(true.B)
        d.io.r(0).bits.id.poke(token.U)
        d.io.r(0).bits.data.poke(value.U)
        d.io.r(0).bits.last.poke(last.B)
        d.io.r(0).ready.expect(true.B)
        d.clock.step()
      }
      d.io.r(0).valid.poke(false.B)
      d.clock.step(6)
      def ordinary(id: Int, addr: BigInt): Unit = {
        d.io.up.ar.bits.id.poke(id.U); d.io.up.ar.bits.addr.poke(addr.U)
        d.io.up.ar.bits.len.poke(1.U); d.io.up.ar.bits.size.poke(5.U)
        d.io.up.ar.bits.burst.poke(1.U); d.io.up.ar.bits.user.poke(0.U); d.io.up.ar.bits.qos.poke(0.U)
        d.io.up.ar.valid.poke(true.B)
        d.io.up.ar.ready.expect(true.B)
        d.clock.step()
        d.io.up.ar.valid.poke(false.B)
      }
      ordinary(8, BigInt("80001000", 16))
      d.io.ar.foreach(_.valid.expect(false.B))
      d.clock.step(4)
      d.io.up.r.valid.expect(true.B)
      d.io.up.r.bits.id.expect(8.U)
      d.io.up.r.bits.data.expect(501.U)
      // This miss must be accepted now, not after the stalled hit response drains.
      ordinary(9, BigInt("80001040", 16))
      d.clock.step(2)
      d.io.ar(1).valid.expect(true.B)
      d.io.ar(1).bits.id.expect(9.U)
      d.io.up.r.bits.data.expect(501.U)
      d.io.up.r.ready.poke(true.B)
      d.clock.step()
      d.io.up.r.bits.data.expect(502.U)
      d.io.up.r.bits.last.expect(true.B)
      d.clock.step()
      d.io.up.r.valid.expect(false.B)
    }
  }

}
