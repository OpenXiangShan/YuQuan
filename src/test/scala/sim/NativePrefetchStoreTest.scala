package OpenMc.sim

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec
import OpenMc.NativePrefetchStore

class NativePrefetchStoreTest extends AnyFlatSpec with ChiselSim {
  private def init(d: NativePrefetchStore): Unit = {
    d.io.enable.poke(true.B)
    d.io.probeLine.poke(0.U)
    d.io.lookup.valid.poke(false.B)
    d.io.lookup.bits.poke(0.U)
    d.io.response.ready.poke(false.B)
    d.io.fill.valid.poke(false.B)
    d.io.fill.bits.line.poke(0.U)
    d.io.fill.bits.data.poke(0.U)
    d.io.invalidate.valid.poke(false.B)
    d.io.invalidate.bits.firstLine.poke(0.U)
    d.io.invalidate.bits.lastLine.poke(0.U)
  }
  private def fill(d: NativePrefetchStore, line: Int, data: BigInt): Unit = {
    d.io.fill.valid.poke(true.B)
    d.io.fill.bits.line.poke(line.U)
    d.io.fill.bits.data.poke(data.U)
    d.clock.step()
    d.io.fill.valid.poke(false.B)
  }
  private def read(d: NativePrefetchStore, line: Int, data: BigInt): Unit = {
    d.io.lookup.bits.poke(line.U)
    d.io.lookup.valid.poke(true.B)
    d.io.hit.expect(true.B)
    d.io.lookup.ready.expect(true.B)
    d.clock.step()
    d.io.lookup.valid.poke(false.B)
    var ticks = 0
    while (!d.io.response.valid.peek().litToBoolean && ticks < 8) { d.clock.step(); ticks += 1 }
    d.io.response.valid.expect(true.B)
    d.io.response.bits.expect(data.U)
    for (_ <- 0 until 3) { d.clock.step(); d.io.response.bits.expect(data.U) }
    d.io.response.ready.poke(true.B)
    d.clock.step()
    d.io.response.ready.poke(false.B)
  }
  behavior of "native SRAM-backed prefetch completion store"
  it should "retain four same-set lines, replace only one victim, and preserve all 512 data bits" in {
    simulate(new NativePrefetchStore(entries = 8, ways = 4, lifetime = 1000)) { d =>
      init(d)
      val values = (0 until 5).map(i => (BigInt(1) << (500 - i)) | BigInt(101 + i))
      for (i <- 0 until 4) fill(d, i * 2, values(i))
      for (i <- 0 until 4) { d.io.probeLine.poke((i * 2).U); d.io.probeHit.expect(true.B) }
      d.io.fill.valid.poke(true.B)
      d.io.fill.bits.line.poke(8.U)
      d.io.fill.bits.data.poke(values(4).U)
      d.io.evicted.expect(1.U)
      d.clock.step()
      d.io.fill.valid.poke(false.B)
      d.io.probeLine.poke(0.U)
      d.io.probeHit.expect(false.B)
      for (i <- 1 until 5) read(d, i * 2, values(i))
    }
  }
  it should "give fills the SRAM port without corrupting a pending demand response" in {
    simulate(new NativePrefetchStore(entries = 8, ways = 2, lifetime = 1000)) { d =>
      init(d)
      fill(d, 0, 111)
      d.io.lookup.valid.poke(true.B)
      d.io.lookup.bits.poke(0.U)
      d.io.fill.valid.poke(true.B)
      d.io.fill.bits.line.poke(4.U)
      d.io.fill.bits.data.poke(222.U)
      d.io.lookup.ready.expect(false.B)
      d.clock.step()
      d.io.fill.valid.poke(false.B)
      d.io.lookup.ready.expect(true.B)
      d.clock.step()
      d.io.lookup.valid.poke(false.B)
      fill(d, 0, 333)
      d.clock.step()
      d.io.response.valid.expect(true.B)
      d.io.response.bits.expect(111.U)
      d.clock.step(3)
      d.io.response.bits.expect(111.U)
      d.io.response.ready.poke(true.B)
      d.clock.step()
      d.io.response.ready.poke(false.B)
      read(d, 0, 333)
      read(d, 4, 222)
    }
  }
  it should "reject same-cycle write conflicts and never resurrect invalid or disabled data" in {
    simulate(new NativePrefetchStore(entries = 8, ways = 2, lifetime = 1000)) { d =>
      init(d)
      fill(d, 0, 111)
      d.io.lookup.bits.poke(0.U)
      d.io.lookup.valid.poke(true.B)
      d.io.invalidate.valid.poke(true.B)
      d.io.invalidate.bits.firstLine.poke(0.U)
      d.io.invalidate.bits.lastLine.poke(0.U)
      d.io.fill.valid.poke(true.B)
      d.io.fill.bits.line.poke(0.U)
      d.io.fill.bits.data.poke(222.U)
      d.io.hit.expect(false.B)
      d.io.invalidated.expect(1.U)
      d.clock.step()
      d.io.lookup.valid.poke(false.B)
      d.io.invalidate.valid.poke(false.B)
      d.io.fill.valid.poke(false.B)
      d.io.probeLine.poke(0.U)
      d.io.probeHit.expect(false.B)
      fill(d, 1, 333)
      d.io.enable.poke(false.B)
      d.clock.step()
      d.io.enable.poke(true.B)
      d.io.probeLine.poke(1.U)
      d.io.probeHit.expect(false.B)
    }
  }
  it should "expire unused lines and retain an already accepted response across disable" in {
    simulate(new NativePrefetchStore(entries = 8, ways = 2, lifetime = 8)) { d =>
      init(d)
      fill(d, 0, 111)
      d.clock.step(9)
      d.io.probeLine.poke(0.U)
      d.io.probeHit.expect(false.B)
      fill(d, 0, 222)
      d.io.lookup.bits.poke(0.U)
      d.io.lookup.valid.poke(true.B)
      d.clock.step()
      d.io.lookup.valid.poke(false.B)
      d.io.enable.poke(false.B)
      d.clock.step(3)
      d.io.response.valid.expect(true.B)
      d.io.response.bits.expect(222.U)
    }
  }
  for (invalidLine <- Seq(0, 2)) {
  it should s"reuse write-invalidated line $invalidLine without counting it as an unused eviction" in {
    simulate(new NativePrefetchStore(entries = 4, ways = 2, lifetime = 1000)) { d =>
      init(d)
      fill(d, 0, 111)
      fill(d, 2, 222)
      d.io.invalidate.valid.poke(true.B)
      d.io.invalidate.bits.firstLine.poke(invalidLine.U)
      d.io.invalidate.bits.lastLine.poke(invalidLine.U)
      d.io.fill.valid.poke(true.B)
      d.io.fill.bits.line.poke(4.U)
      d.io.fill.bits.data.poke(333.U)
      d.io.invalidated.expect(1.U)
      d.io.evicted.expect(0.U)
      d.clock.step()
      d.io.invalidate.valid.poke(false.B)
      d.io.fill.valid.poke(false.B)
      read(d, 4, 333)
      read(d, 2 - invalidLine, if (invalidLine == 0) 222 else 111)
    }
  }

  }
}
