package OpenMc.sim

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class PrefetchReadRouterTest extends AnyFlatSpec with ChiselSim {
  private def address(b: YuQuanAxiAddrBits, id: Int, ch: Int): Unit = {
    b.id.poke(id.U)
    b.addr.poke((BigInt("80001000", 16) + ch * 64).U)
    b.len.poke(1.U); b.size.poke(5.U); b.burst.poke(1.U)
    b.user.poke(0.U); b.qos.poke(0.U)
  }
  private def init(d: PrefetchReadRouter): Unit = {
    d.io.normal.valid.poke(false.B)
    d.io.speculative.valid.poke(false.B)
    address(d.io.normal.bits, 1, 0)
    address(d.io.speculative.bits, 100, 0)
    d.io.channel.foreach(_.ready.poke(false.B))
    d.io.route.ready.poke(true.B)
  }
  behavior of "atomic idle-only speculative routing"
  for (ch <- 0 until 2) {
    it should s"issue speculation to channel $ch without occupying the ordinary hold" in {
      simulate(new PrefetchReadRouter) { d =>
        init(d)
        address(d.io.speculative.bits, 100, ch)
        d.io.speculative.valid.poke(true.B)
        d.io.channel(ch).ready.poke(true.B)
        d.io.speculative.ready.expect(true.B)
        d.io.channel(ch).valid.expect(true.B)
        d.io.channel(ch).bits.id.expect(100.U)
        d.io.route.bits.expect((ch == 1).B)
        d.clock.step()
        d.io.speculative.valid.poke(false.B)
        d.io.ordinaryEmpty.expect(true.B)
        // A normal request immediately follows: original one-cycle hold, no extra cycle.
        d.io.normal.valid.poke(true.B)
        address(d.io.normal.bits, 2, ch)
        d.io.normal.ready.expect(true.B)
        d.io.channel(ch).valid.expect(false.B)
        d.clock.step()
        d.io.normal.valid.poke(false.B)
        d.io.channel(ch).valid.expect(true.B)
        d.io.channel(ch).bits.id.expect(2.U)
        println(s"IDLE_ROUTER,channel=$ch,normal_original_stages=1,normal_added_stages=0")
      }
    }
  }
  it should "never commit a stalled speculative candidate and accept a later normal AR immediately" in {
    simulate(new PrefetchReadRouter) { d =>
      init(d)
      d.io.speculative.valid.poke(true.B)
      d.io.speculative.ready.expect(false.B)
      d.io.channel.foreach(_.valid.expect(false.B))
      d.clock.step(5)
      d.io.normal.valid.poke(true.B)
      d.io.channel(0).ready.poke(true.B)
      d.io.speculative.ready.expect(false.B)
      d.io.normal.ready.expect(true.B)
      d.clock.step()
      d.io.normal.valid.poke(false.B)
      d.io.channel(0).valid.expect(true.B)
      d.io.channel(0).bits.id.expect(1.U)
      d.io.speculative.ready.expect(false.B)
    }
  }
  it should "require response-route space and let normal traffic win after route backpressure" in {
    simulate(new PrefetchReadRouter) { d =>
      init(d)
      d.io.speculative.valid.poke(true.B)
      d.io.channel(0).ready.poke(true.B)
      d.io.route.ready.poke(false.B)
      d.io.speculative.ready.expect(false.B)
      d.io.channel(0).valid.expect(false.B)
      d.io.normal.valid.poke(true.B)
      d.io.normal.ready.expect(true.B)
      d.clock.step()
      d.io.normal.valid.poke(false.B)
      d.io.route.ready.poke(true.B)
      d.io.speculative.ready.expect(false.B)
      d.io.channel(0).valid.expect(true.B)
      d.io.channel(0).bits.id.expect(1.U)
    }
  }
  it should "not allocate the ordinary response-route queue for a speculative request" in {
    simulate(new PrefetchReadRouter) { d =>
      init(d)
      d.io.speculative.valid.poke(true.B)
      d.io.channel(0).ready.poke(true.B)
      d.io.speculative.ready.expect(true.B)
      d.io.channel(0).valid.expect(true.B)
      d.io.route.valid.expect(false.B)
    }
  }

}
