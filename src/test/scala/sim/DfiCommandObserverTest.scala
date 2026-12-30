package OpenMc.sim

import chisel3._
import chisel3.simulator.scalatest.ChiselSim
import org.scalatest.flatspec.AnyFlatSpec

class DfiCommandObserverTest extends AnyFlatSpec with ChiselSim {
  behavior of "MC-edge qualified physical command counts"
  it should "count both phases and channels but never count held values on root-only cycles" in {
    simulate(new DfiCommandObserver) { d =>
      d.io.mcEdge.poke(true.B)
      d.io.command(0).valid.poke(3.U); d.io.command(0).kinds.poke("h32".U)
      d.io.command(1).valid.poke(3.U); d.io.command(1).kinds.poke("h21".U)
      d.io.events.readCommands.expect(2.U)
      d.io.events.writeCommands.expect(1.U)
      d.io.events.activateCommands.expect(1.U)
      d.io.events.prechargeCommands.expect(0.U)
      d.io.mcEdge.poke(false.B)
      d.io.events.readCommands.expect(0.U)
      d.io.events.writeCommands.expect(0.U)
      d.io.events.activateCommands.expect(0.U)
      d.io.mcEdge.poke(true.B)
      d.io.command(1).kinds.poke("h54".U)
      d.io.events.prechargeCommands.expect(1.U)
      d.io.events.refreshCommands.expect(1.U)
      d.io.command(1).valid.poke(0.U)
      d.io.events.prechargeCommands.expect(0.U)
      d.io.events.refreshCommands.expect(0.U)
    }
  }
}
