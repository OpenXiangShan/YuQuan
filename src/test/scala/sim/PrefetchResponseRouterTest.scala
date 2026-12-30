package OpenMc.sim

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class PrefetchResponseRouterTest extends AnyFlatSpec with ChiselSim {
  private val token = PrefetchReadCache.InternalIdBase
  private def init(d: PrefetchResponseRouter): Unit = {
    d.io.route.valid.poke(false.B); d.io.route.bits.poke(false.B)
    d.io.out.ready.poke(true.B)
    d.io.channel.foreach { r =>
      r.valid.poke(false.B)
      r.bits.id.poke(0.U); r.bits.data.poke(0.U)
      r.bits.resp.poke(0.U); r.bits.user.poke(0.U); r.bits.last.poke(false.B)
    }
  }
  private def reply(d: PrefetchResponseRouter, ch: Int, id: BigInt, data: Int, last: Boolean): Unit = {
    d.io.channel(ch).valid.poke(true.B)
    d.io.channel(ch).bits.id.poke(id.U)
    d.io.channel(ch).bits.data.poke(data.U)
    d.io.channel(ch).bits.last.poke(last.B)
  }
  behavior of "isolated speculative returns and original ordinary response ordering"
  it should "return normal data without waiting for a missing speculative response on another channel" in {
    simulate(new PrefetchResponseRouter) { d =>
      init(d)
      // A speculative AR to channel 0 has no ordinary route entry.
      d.io.route.valid.poke(true.B); d.io.route.bits.poke(true.B)
      reply(d, 1, 7, 101, last = true)
      d.io.out.valid.expect(true.B)
      d.io.out.bits.id.expect(7.U)
      d.io.channel(1).ready.expect(true.B)
      d.io.route.ready.expect(true.B)
      println("IDLE_RESPONSE,missing_spec_channel=0,normal_channel=1,normal_extra_wait=0")
    }
  }
  it should "prioritize ready ordinary data over speculative data in the same cycle" in {
    simulate(new PrefetchResponseRouter) { d =>
      init(d)
      d.io.route.valid.poke(true.B); d.io.route.bits.poke(true.B)
      reply(d, 0, token, 202, last = true)
      reply(d, 1, 7, 101, last = true)
      d.io.out.bits.id.expect(7.U)
      d.io.channel(0).ready.expect(false.B)
      d.io.channel(1).ready.expect(true.B)
      d.clock.step()
      d.io.route.valid.poke(false.B); d.io.channel(1).valid.poke(false.B)
      d.io.out.valid.expect(true.B)
      d.io.out.bits.id.expect(token.U)
      d.io.route.ready.expect(false.B)
      d.io.channel(0).ready.expect(true.B)
    }
  }
  it should "drain speculative data without consuming a waiting normal route" in {
    simulate(new PrefetchResponseRouter) { d =>
      init(d)
      d.io.route.valid.poke(true.B); d.io.route.bits.poke(true.B)
      reply(d, 0, token, 202, last = true)
      d.io.out.bits.id.expect(token.U)
      d.io.route.ready.expect(false.B)
      d.clock.step()
      d.io.channel(0).valid.poke(false.B)
      reply(d, 1, 7, 101, last = true)
      d.io.out.bits.id.expect(7.U)
      d.io.route.ready.expect(true.B)
    }
  }
  it should "retain stalled output identity when another channel becomes ready" in {
    simulate(new PrefetchResponseRouter) { d =>
      init(d)
      reply(d, 0, token, 202, last = true)
      d.io.out.ready.poke(false.B)
      d.io.out.bits.id.expect(token.U)
      d.clock.step()
      d.io.route.valid.poke(true.B); d.io.route.bits.poke(true.B)
      reply(d, 1, 7, 101, last = true)
      d.io.out.bits.id.expect(token.U)
      d.io.out.bits.data.expect(202.U)
      d.io.route.ready.expect(false.B)
      d.io.out.ready.poke(true.B)
      d.clock.step()
      d.io.channel(0).valid.poke(false.B)
      d.io.out.bits.id.expect(7.U)
    }
  }
  it should "keep normal beats ordered and pop a route only on its last accepted beat" in {
    simulate(new PrefetchResponseRouter) { d =>
      init(d)
      d.io.route.valid.poke(true.B); d.io.route.bits.poke(true.B)
      reply(d, 0, 8, 303, last = true) // Younger normal response cannot overtake.
      reply(d, 1, 7, 101, last = false)
      d.io.out.bits.id.expect(7.U)
      d.io.route.ready.expect(false.B)
      d.io.channel(0).ready.expect(false.B)
      d.clock.step()
      reply(d, 1, 7, 202, last = true)
      d.io.out.ready.poke(false.B)
      d.io.route.ready.expect(false.B)
      d.clock.step()
      d.io.out.ready.poke(true.B)
      d.io.route.ready.expect(true.B)
    }
  }
}
