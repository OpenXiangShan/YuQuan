package OpenMc.sim

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class ReadServiceObserverTest extends AnyFlatSpec with ChiselSim {
  private def init(d: ReadServiceObserver): Unit = {
    d.io.start.valid.poke(false.B); d.io.start.bits.poke(0.U)
    d.io.response.valid.poke(false.B); d.io.response.bits.id.poke(0.U)
    d.io.response.bits.last.poke(false.B)
  }
  private def start(d: ReadServiceObserver, id: Int): Unit = {
    d.io.start.valid.poke(true.B); d.io.start.bits.poke(id.U)
    d.clock.step(); d.io.start.valid.poke(false.B)
  }
  private def response(d: ReadServiceObserver, id: Int, last: Boolean): Unit = {
    d.io.response.valid.poke(true.B); d.io.response.bits.id.poke(id.U)
    d.io.response.bits.last.poke(last.B)
  }
  behavior of "passive ordinary-AR to upstream-R service observation"
  it should "measure first and last accepted beats without resampling a stalled interval" in {
    simulate(new ReadServiceObserver(4)) { d =>
      init(d); start(d, 7); d.clock.step(4)
      response(d, 7, false)
      d.io.events.firstCycles.expect(5.U); d.io.events.firstSamples.expect(1.U)
      d.io.events.lastSamples.expect(0.U)
      d.clock.step(); d.io.response.valid.poke(false.B); d.clock.step(3)
      response(d, 7, true)
      d.io.events.firstSamples.expect(0.U)
      d.io.events.lastCycles.expect(9.U); d.io.events.lastSamples.expect(1.U)
    }
  }
  it should "choose oldest same-ID request even when a younger request reuses a lower slot" in {
    simulate(new ReadServiceObserver(4)) { d =>
      init(d); start(d, 9); start(d, 7)
      response(d, 9, true); d.clock.step(); d.io.response.valid.poke(false.B)
      start(d, 7)
      response(d, 7, true)
      d.io.events.lastCycles.expect(3.U); d.clock.step()
      d.io.events.lastCycles.expect(2.U); d.io.events.lastSamples.expect(1.U)
    }
  }
  it should "fail closed on tracker overflow and count unmatched completions rather than invent means" in {
    simulate(new ReadServiceObserver(2)) { d =>
      init(d); start(d, 1); start(d, 2)
      d.io.start.valid.poke(true.B); d.io.start.bits.poke(3.U)
      d.io.events.trackingDropped.expect(1.U); d.clock.step(); d.io.start.valid.poke(false.B)
      response(d, 1, true); d.clock.step()
      response(d, 2, true); d.clock.step()
      response(d, 3, true)
      d.io.events.untrackedLast.expect(1.U); d.io.events.lastSamples.expect(0.U)
      d.clock.step(); d.io.response.valid.poke(false.B)
      start(d, 4); response(d, 4, true)
      d.io.events.lastSamples.expect(1.U); d.io.events.lastCycles.expect(1.U)
    }
  }
  it should "handle zero-latency single-beat and simultaneous unrelated completion and start" in {
    simulate(new ReadServiceObserver(4)) { d =>
      init(d)
      d.io.start.valid.poke(true.B); d.io.start.bits.poke(5.U)
      response(d, 5, true)
      d.io.events.firstSamples.expect(1.U); d.io.events.lastSamples.expect(1.U)
      d.io.events.firstCycles.expect(0.U); d.io.events.lastCycles.expect(0.U)
      d.clock.step(); d.io.start.valid.poke(false.B); d.io.response.valid.poke(false.B)
      start(d, 6)
      d.io.start.valid.poke(true.B); d.io.start.bits.poke(7.U)
      response(d, 6, true); d.io.events.lastCycles.expect(1.U)
      d.clock.step(); d.io.start.valid.poke(false.B)
      response(d, 7, true); d.io.events.lastCycles.expect(1.U)
    }
  }
}
