/***************************************************************************************
 * Copyright (c) 2026 Beijing Institute of Open Source Chip (BOSC)
 * Copyright (c) 2026 Institute of Computing Technology, Chinese Academy of Sciences (ICT, CAS)
 * YuQuan is licensed under Mulan PSL v2.
 * You may obtain a copy at http://license.coscl.org.cn/MulanPSL2
 ***************************************************************************************/
package OpenMc.sim

import chisel3._
import chisel3.util._

// Observation only. Ordinary means a command in the normal bank queue,
// not necessarily a CPU demand. Parked hints, including promotions, are excluded.
class BankPerfSample extends Bundle {
  val readRowHit = Bool()
  val readRowClosed = Bool()
  val readRowConflict = Bool()
  val writeRowHit = Bool()
  val writeRowClosed = Bool()
  val writeRowConflict = Bool()
  val readBankCycles = UInt(32.W)
  val writeBankCycles = UInt(32.W)
  val readBankSamples = Bool()
  val writeBankSamples = Bool()
  val readNeedAct = Bool()
  val readNeedPre = Bool()
}

class SchedulerPerfSample extends Bundle {
  // All traffic. Count residence from CmdStation enqueue to its output handshake.
  val readStationCycles = UInt(40.W)
  val writeStationCycles = UInt(40.W)
  val readStationSamples = UInt(8.W)
  val writeStationSamples = UInt(8.W)
  // Count per station (bank group), except per-bank output stalls and dispatches.
  val readStationEnqueues = UInt(8.W)
  val readStationBlocked = UInt(8.W)
  val readStationFullBlocked = UInt(8.W)
  val readStationNoGrant = UInt(8.W)
  val readBankOutputBlocked = UInt(8.W)
  val readContendedDispatch = UInt(8.W)
  val schedulerEmptyCycles = Bool()
}

class ChannelPerfSample extends Bundle {
  val banks = Vec(32, new BankPerfSample)
  val scheduler = new SchedulerPerfSample
  val idle = Bool()
  val unsafe = Bool()
}
