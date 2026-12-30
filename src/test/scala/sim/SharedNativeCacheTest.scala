package OpenMc.sim

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec
import OpenMc.SharedNativeCacheArray

class SharedNativeCacheTest extends AnyFlatSpec with ChiselSim {
  private def init(d: SharedNativeCacheArray): Unit = {
    d.io.prefetch.enable.poke(true.B)
    d.io.prefetch.probeLine.poke(0.U)
    d.io.prefetch.lookup.valid.poke(false.B)
    d.io.prefetch.lookup.bits.poke(0.U)
    d.io.prefetch.response.ready.poke(false.B)
    d.io.prefetch.fill.valid.poke(false.B)
    d.io.prefetch.fill.bits.line.poke(0.U)
    d.io.prefetch.fill.bits.data.poke(0.U)
    d.io.prefetch.invalidate.valid.poke(false.B)
    d.io.prefetch.invalidate.bits.firstLine.poke(0.U)
    d.io.prefetch.invalidate.bits.lastLine.poke(0.U)
    d.io.normalTagRead.valid.poke(false.B)
    d.io.normalTagRead.bits.poke(0.U)
    d.io.normalTagWrite.valid.poke(false.B)
    d.io.normalTagWrite.bits.set.poke(0.U)
    d.io.normalTagWrite.bits.waymask.poke(1.U)
    d.io.normalTagWrite.bits.data.tag.poke(0.U)
    d.io.normalTagWrite.bits.data.valid.poke(false.B)
    d.io.normalTagWrite.bits.data.dirty.poke(false.B)
    d.io.normalTagWrite.bits.data.ready.poke(true.B)
    d.io.normalDataRead.valid.poke(false.B)
    d.io.normalDataRead.bits.poke(0.U)
    d.io.normalDataWrite.valid.poke(false.B)
    d.io.normalDataWrite.bits.set.poke(0.U)
    d.io.normalDataWrite.bits.waymask.poke(1.U)
    d.io.normalDataWrite.bits.data.poke(0.U)
  }
  behavior of "one native cache shared with best-effort prefetch"
  it should "match a four-way set combinationally and return the same native data array contents" in {
    simulate(new SharedNativeCacheArray(sets = 4, ways = 4, lifetime = 1000)) { d =>
      init(d)
      for (i <- 0 until 4) {
        d.io.prefetch.fill.valid.poke(true.B)
        d.io.prefetch.fill.bits.line.poke((i * 4).U)
        d.io.prefetch.fill.bits.data.poke((100 + i).U)
        d.io.prefetch.fill.ready.expect(true.B)
        d.clock.step()
      }
      d.io.prefetch.fill.valid.poke(false.B)
      for (i <- 0 until 4) {
        d.io.prefetch.probeLine.poke((i * 4).U)
        d.io.prefetch.probeHit.expect(true.B)
      }
      d.io.prefetch.probeLine.poke(16.U)
      d.io.prefetch.probeHit.expect(false.B)
      // Observe the prefetched line through the native array's normal data port.
      d.io.normalDataRead.valid.poke(true.B)
      d.io.normalDataRead.bits.poke(0.U)
      d.clock.step()
      d.io.normalDataRead.valid.poke(false.B)
      for (i <- 0 until 4) d.io.normalDataResponse(i).expect((100 + i).U)
      d.io.prefetch.lookup.valid.poke(true.B)
      d.io.prefetch.lookup.bits.poke(8.U)
      d.io.prefetch.lookup.ready.expect(true.B)
      d.clock.step()
      d.io.prefetch.lookup.valid.poke(false.B)
      d.clock.step()
      d.io.prefetch.response.valid.expect(true.B)
      d.io.prefetch.response.bits.expect(102.U)
      // Replacing the native location cannot corrupt an accepted hit snapshot.
      d.io.normalDataWrite.valid.poke(true.B)
      d.io.normalDataWrite.bits.set.poke(0.U)
      d.io.normalDataWrite.bits.waymask.poke(4.U)
      d.io.normalDataWrite.bits.data.poke(999.U)
      d.clock.step(2)
      d.io.prefetch.response.bits.expect(102.U)
    }
  }
  it should "keep exact misses visible while the normal SRAM port and a hit response are busy" in {
    simulate(new SharedNativeCacheArray(sets = 4, ways = 4, lifetime = 1000)) { d =>
      init(d)
      d.io.prefetch.fill.valid.poke(true.B)
      d.io.prefetch.fill.bits.data.poke(123.U)
      d.clock.step()
      d.io.prefetch.fill.valid.poke(false.B)
      d.io.normalDataWrite.valid.poke(true.B)
      d.io.prefetch.lookup.valid.poke(true.B)
      d.io.prefetch.lookup.ready.expect(false.B)
      d.io.prefetch.lookup.bits.poke(99.U)
      d.io.prefetch.hit.expect(false.B)
      d.io.prefetch.probeLine.poke(99.U)
      d.io.prefetch.probeHit.expect(false.B)
      d.io.normalDataWrite.ready.expect(true.B)
    }
  }
  it should "protect dirty and unready native lines and invalidate on writes without stale hits" in {
    simulate(new SharedNativeCacheArray(sets = 4, ways = 4, lifetime = 1000)) { d =>
      init(d)
      d.io.normalTagWrite.valid.poke(true.B)
      d.io.normalTagWrite.bits.waymask.poke(15.U)
      d.io.normalTagWrite.bits.data.valid.poke(true.B)
      d.io.normalTagWrite.bits.data.dirty.poke(true.B)
      d.clock.step()
      d.io.normalTagWrite.valid.poke(false.B)
      d.io.prefetch.fill.valid.poke(true.B)
      d.io.prefetch.fill.ready.expect(false.B)
      d.io.prefetch.fill.valid.poke(false.B)
      d.io.normalTagWrite.valid.poke(true.B)
      d.io.normalTagWrite.bits.data.dirty.poke(false.B)
      d.io.normalTagWrite.bits.data.ready.poke(false.B)
      d.clock.step()
      d.io.normalTagWrite.valid.poke(false.B)
      d.io.prefetch.fill.valid.poke(true.B)
      d.io.prefetch.fill.ready.expect(false.B)
      d.io.prefetch.fill.valid.poke(false.B)
      d.io.normalTagWrite.valid.poke(true.B)
      d.io.normalTagWrite.bits.data.valid.poke(false.B)
      d.clock.step()
      d.io.normalTagWrite.valid.poke(false.B)
      d.io.prefetch.fill.valid.poke(true.B)
      d.io.prefetch.fill.ready.expect(true.B)
      d.clock.step()
      d.io.prefetch.fill.valid.poke(false.B)
      d.io.prefetch.probeHit.expect(true.B)
      d.io.prefetch.invalidate.valid.poke(true.B)
      d.io.prefetch.probeHit.expect(false.B)
      d.clock.step()
      d.io.prefetch.invalidate.valid.poke(false.B)
      d.io.prefetch.probeHit.expect(false.B)
    }
  }
}
