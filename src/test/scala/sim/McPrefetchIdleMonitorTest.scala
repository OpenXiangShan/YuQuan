package OpenMc.sim

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class McPrefetchIdleMonitorTest extends AnyFlatSpec with ChiselSim {
  private def init(d: McPrefetchIdleMonitor): Unit = {
    d.io.ar.poke(false.B)
    d.io.rlast.poke(false.B)
    d.io.aw.valid.poke(false.B)
    d.io.aw.bits.poke(0.U)
    d.io.physicalWrite.poke(false.B)
    d.io.recoveryCycles.poke(4.U)
    d.io.maintenanceIdle.poke(true.B)
    d.io.bypass.poke(true.B)
  }
  behavior of "MC transaction drain, independent of early B responses"
  it should "remain busy until the last normal or speculative read response" in {
    simulate(new McPrefetchIdleMonitor) { d =>
      init(d)
      d.io.idle.expect(true.B)
      d.io.ar.poke(true.B)
      d.io.idle.expect(false.B)
      d.clock.step(2)
      d.io.ar.poke(false.B)
      d.io.readPending.expect(2.U)
      d.io.idle.expect(false.B)
      d.io.rlast.poke(true.B)
      d.clock.step()
      d.io.readPending.expect(1.U)
      d.io.idle.expect(false.B)
      d.clock.step()
      d.io.rlast.poke(false.B)
      d.io.idle.expect(true.B)
    }
  }
  for ((len, nativeWrites) <- Seq((0, 1), (1, 1), (2, 2), (255, 128))) {
    it should s"hold AWLEN=$len busy through $nativeWrites physical writes and the DFI recovery guard" in {
      simulate(new McPrefetchIdleMonitor) { d =>
        init(d)
        d.io.aw.valid.poke(true.B)
        d.io.aw.bits.poke(len.U)
        d.io.idle.expect(false.B)
        d.clock.step()
        d.io.aw.valid.poke(false.B)
        d.io.writePending.expect(nativeWrites.U)
        // An arbitrary early B could have returned here: it cannot release this debt.
        d.clock.step(10)
        d.io.idle.expect(false.B)
        d.io.physicalWrite.poke(true.B)
        for (left <- nativeWrites to 1 by -1) {
          d.io.writePending.expect(left.U)
          d.io.idle.expect(false.B)
          d.clock.step()
        }
        d.io.physicalWrite.poke(false.B)
        d.io.writePending.expect(0.U)
        for (_ <- 0 until 4) { d.io.idle.expect(false.B); d.clock.step() }
        d.io.idle.expect(true.B)
        println(s"IDLE_MONITOR,awlen=$len,nativeWrites=$nativeWrites,early_B_cannot_release=true,recoveryCycles=4")
      }
    }
  }
  it should "deny permission during maintenance and unsupported cache-enabled operation" in {
    simulate(new McPrefetchIdleMonitor) { d =>
      init(d)
      d.io.maintenanceIdle.poke(false.B)
      d.io.idle.expect(false.B)
      d.io.maintenanceIdle.poke(true.B)
      d.io.bypass.poke(false.B)
      d.io.idle.expect(false.B)
      d.io.bypass.poke(true.B)
      d.io.idle.expect(true.B)
    }
  }
  it should "fail closed rather than change ordinary behavior on untracked backend activity" in {
    simulate(new McPrefetchIdleMonitor) { d =>
      init(d)
      d.io.physicalWrite.poke(true.B)
      d.clock.step()
      d.io.physicalWrite.poke(false.B)
      d.io.unsafe.expect(true.B)
      d.io.writePending.expect(0.U)
      d.clock.step(10)
      d.io.idle.expect(false.B)
    }
  }

}
