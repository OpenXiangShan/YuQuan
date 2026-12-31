/***************************************************************************************
 * Copyright (c) 2026 Beijing Institute of Open Source Chip (BOSC)
 * Copyright (c) 2026 Institute of Computing Technology, Chinese Academy of Sciences (ICT, CAS)
 * YuQuan is licensed under Mulan PSL v2.
 * You may obtain a copy at http://license.coscl.org.cn/MulanPSL2
 ***************************************************************************************/
package OpenMc.sim

import chisel3._
import chisel3.util._

class DfiCommandSample extends Bundle {
  val readCommands = UInt(16.W)
  val writeCommands = UInt(16.W)
  val activateCommands = UInt(16.W)
  val prechargeCommands = UInt(16.W)
  val refreshCommands = UInt(16.W)
}

/** Count decoded physical command phases once per MC clock-enable, not once
  * per root cycle. Counts all traffic; no demand/speculation attribution.
  */
class DfiCommandObserver extends Module {
  val io = IO(new Bundle {
    val mcEdge = Input(Bool())
    val command = Input(Vec(2, new Bundle {
      val valid = UInt(2.W)
      val kinds = UInt(8.W)
    }))
    val events = Output(new DfiCommandSample)
  })
  def count(kind: Int): UInt = PopCount((0 until 2).flatMap(ch =>
    (0 until 2).map(phase => io.mcEdge && io.command(ch).valid(phase) &&
      io.command(ch).kinds(phase * 4 + 3, phase * 4) === kind.U)))
  io.events.readCommands := count(2)
  io.events.writeCommands := count(3)
  io.events.activateCommands := count(1)
  io.events.prechargeCommands := count(4)
  io.events.refreshCommands := count(5)
}
