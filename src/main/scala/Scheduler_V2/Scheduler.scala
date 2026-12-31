/***************************************************************************************
* Copyright (c) 2021-2026 Beijing Institute of Open Source Chip (BOSC)
* Copyright (c) 2020-2026 Institute of Computing Technology, Chinese Academy of Sciences (ICT，CAS)
* 
* YuQuan is licensed under Mulan PSL v2.
* You can use this software according to the terms and conditions of the Mulan PSL v2.
* You may obtain a copy of Mulan PSL v2 at:
*          http://license.coscl.org.cn/MulanPSL2
*
* THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND,
* EITHER EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO NON-INFRINGEMENT,
* MERCHANTABILITY OR FIT FOR A PARTICULAR PURPOSE.
*   
* See the Mulan PSL v2 for more details.
***************************************************************************************/
package OpenMc
import chisel3.util._
import chisel3.experimental.BundleLiterals._
import chisel3._
import scopt.Read

class SchedulerSCGCmd(tokLen:Int) extends SplitCmdIO(tokLen) {
  val isRd = Bool()
}


class Scheduler(WrentNum:Int = BUNDLE_PARAM.WrSchedulerQueueDepth , RdentNum:Int = BUNDLE_PARAM.RdSchedulerQueueDepth, fTokLen:Int = 7, cTokLen:Int = 13 , WfTokLen:Int = 9, WcTokLen:Int = 15) extends Module with OSMCParameter {
  val bgNum  = math.pow(2, BG_WIDTH+RANK_WIDTH).toInt
  val baPerBg  = math.pow(2, BANK_WIDTH).toInt
  val allBankNum = bgNum * baPerBg
  val tokMax  = math.max(fTokLen, cTokLen)
  val org = StationOrg.PerBg

  val io = IO(new Bundle {
    val cmdInRead =Flipped(new Bundle {
        val filterCmd = Decoupled(new SplitCmdIO(fTokLen))
        val cacheCmd  = Decoupled(new SplitCmdIO(cTokLen))
      })
    val cmdInWrite = Flipped(new Bundle {
        val filterCmd = Decoupled(new SplitCmdIO(WfTokLen))
        val cacheCmd  = Decoupled(new SplitCmdIO(WcTokLen))
      })
    val cmdOut   = Vec(bgNum * baPerBg, Decoupled(new SchedulerSCGCmd(tokMax + 1)))
    val perf = Output(new OpenMc.sim.SchedulerPerfSample)
    val SchedulerQueueIsEmpty = Bool()
    val scgOpenRowState = Flipped(Vec(allBankNum, Valid(UInt(BUNDLE_PARAM.ROW_WIDTH.W))))
    val pendingSameRowHit = Output(Vec(allBankNum, Bool()))
    val readPulse = Input(Vec(allBankNum, new RlpReadPulse))
    val scgRowSwitchBlocked = Input(Vec(allBankNum, Bool()))
  })
  val inAdapter = Module(new CmdDispatcher(fTokLen, cTokLen,WfTokLen, WcTokLen)).io
  val confCtrl  = Seq.fill(bgNum)(Module(new ConflictCtrl(gen = inAdapter.Cmd2Conf(0).bits.cloneType))).map(_.io)
  private val readStations = Seq.fill(bgNum)(Module(new CmdStation(entNum = RdentNum, gen = new SplitCmdIO(confCtrl(0).cmdOut.bits.token.getWidth){val isRd = Bool()}, org, 3, 14, rlp = RlpQos.enabled)))
  val rdSt = readStations.map(_.io)
  val events = IO(Output(RlpEvent.counts))
  private val results = readStations.flatMap(_.outcomes.toSeq)
  require(results.size < 256)
  private val fired = rdSt.map(_.cmdIn)
  events := VecInit(RlpEvent.names.map(name => PopCount(results.map(_ === RlpEvent.code(name)))) ++ Seq(
    PopCount(fired.map(_.fire)),
    PopCount(readStations.flatMap(_.switchCandidates.toSeq)),
    PopCount(fired.map(c => c.fire && c.bits.pri === 3.U)),
    PopCount(fired.map(c => c.fire && (c.bits.pri === 1.U || c.bits.pri === 2.U)))
  ) ++ RlpEvent.late.indices.map(k => readStations.map(_.lateEvents(k)).reduce(_ +& _)))
  val wrSt = Seq.fill(bgNum)(Module(new CmdStation(entNum = WrentNum, gen = confCtrl(0).cmdOut.bits.cloneType, org, 2, WrentNum))).map(_.io)
  val rwSwitch = Module(new RWSwitch(org)).io
//------------------------------------------------------------
// Connect Submodules' Input
//------------------------------------------------------------
  // Adapter
  inAdapter.filterRcmd   <> io.cmdInRead.filterCmd
  inAdapter.filterWcmd   <> io.cmdInWrite.filterCmd
  inAdapter.cacheRcmd    <> io.cmdInRead.cacheCmd
  inAdapter.cacheWcmd    <> io.cmdInWrite.cacheCmd
  // conflict control
  confCtrl.zipWithIndex.foreach{case (ctrl, idx) => ctrl.cmdIn :<>= inAdapter.Cmd2Conf(idx)}
  for (i <- 0 until bgNum) {
    confCtrl(i).conflict(0) := rdSt(i).conflict
    confCtrl(i).conflict(1) := wrSt(i).conflict 
  }
  // r/w station
  for (i <- 0 until bgNum) {
    rdSt(i).cmdDetect := confCtrl(i).cmdDetect
    rdSt(i).cmdIn.bits.unsafe :<>= confCtrl(i).cmdOut.bits.unsafe
    rdSt(i).cmdIn.valid := confCtrl(i).cmdOut.valid && confCtrl(i).cmdOut.bits.isRd

    wrSt(i).cmdDetect := confCtrl(i).cmdDetect
    wrSt(i).cmdIn.bits :<>= confCtrl(i).cmdOut.bits
    wrSt(i).cmdIn.valid := confCtrl(i).cmdOut.valid && !confCtrl(i).cmdOut.bits.isRd

    confCtrl(i).cmdOut.ready := Mux(confCtrl(i).cmdOut.bits.isRd, rdSt(i).cmdIn.ready, wrSt(i).cmdIn.ready)
    for (j <- 0 until baPerBg) {
      val bankIdx = i * baPerBg + j
      rdSt(i).readPulse(j) := io.readPulse(bankIdx)
      wrSt(i).readPulse(j) := 0.U.asTypeOf(new RlpReadPulse)
      rdSt(i).blockSwitch(j) := io.scgRowSwitchBlocked(bankIdx) || wrSt(i).pendingSameRowHit(j)
      wrSt(i).blockSwitch(j) := true.B
      rdSt(i).openRowProbe(j).valid := io.scgOpenRowState(bankIdx).valid
      rdSt(i).openRowProbe(j).bits := io.scgOpenRowState(bankIdx).bits
      wrSt(i).openRowProbe(j).valid := io.scgOpenRowState(bankIdx).valid
      wrSt(i).openRowProbe(j).bits := io.scgOpenRowState(bankIdx).bits
      io.pendingSameRowHit(bankIdx) := rdSt(i).pendingSameRowHit(j) || wrSt(i).pendingSameRowHit(j)
    }
  }
  rdSt.foreach(_.grant := rwSwitch.grantRead)
  wrSt.foreach(_.grant := rwSwitch.grantWrite)
  // rwSwitch
  rwSwitch.readUrgent   :<>= rdSt.map(_.conflict)
  rwSwitch.writeUrgent  :<>= wrSt.map(_.conflict)
  rwSwitch.readHigh     :<>= rdSt.map(_.high)
  rwSwitch.writeHigh    :<>= wrSt.map(_.high)
  rwSwitch.readLow      :<>= rdSt.map(_.low)
  rwSwitch.writeLow     :<>= wrSt.map(_.low)
//------------------------------------------------------------
// Output Connection
//------------------------------------------------------------
  io.cmdOut.foreach(_.valid := false.B)
  io.cmdOut.foreach(_.bits := DontCare)
  wrSt.foreach(_.cmdOut.foreach(_.ready := false.B))
  rdSt.foreach(_.cmdOut.foreach(_.ready := false.B))
  when(rwSwitch.grantRead) { // read
    for (i <- 0 until bgNum) {
      for (j <- 0 until baPerBg) {
        io.cmdOut(i * baPerBg + j).bits.unsafe :<>= rdSt(i).cmdOut(j).bits.unsafe
        io.cmdOut(i * baPerBg + j).valid := rdSt(i).cmdOut(j).valid
        rdSt(i).cmdOut(j).ready := io.cmdOut(i * baPerBg + j).ready
      }
    }
  }.elsewhen(rwSwitch.grantWrite) { // write
    for (i <- 0 until bgNum) {
      for (j <- 0 until baPerBg) {
        io.cmdOut(i * baPerBg + j) :<>= wrSt(i).cmdOut(j)
      }
    }
  }
//detect the number of cheduler queue entrys
val ReadVec = VecInit(Seq.fill(bgNum)(false.B))
val WriteVec = VecInit(Seq.fill(bgNum)(false.B))
dontTouch(ReadVec)
dontTouch(WriteVec)
for(i <- 0 until bgNum){
  ReadVec(i) := rdSt(i).VldentryNum.orR
}
for(i <- 0 until bgNum){
  WriteVec(i) := wrSt(i).VldentryNum.orR
}
io.SchedulerQueueIsEmpty := !(ReadVec.asUInt.orR) & !(WriteVec.asUInt.orR) 
  io.perf.readStationEnqueues := PopCount(rdSt.map(_.cmdIn.fire))
  io.perf.readStationBlocked := PopCount(rdSt.map(s => s.cmdIn.valid && !s.cmdIn.ready))
  io.perf.readStationFullBlocked := PopCount(rdSt.map(s =>
    s.cmdIn.valid && !s.cmdIn.ready && s.VldentryNum === RdentNum.U))
  io.perf.readStationNoGrant := PopCount(rdSt.map(s => s.VldentryNum.orR && !s.grant))
  io.perf.readBankOutputBlocked := PopCount(rdSt.flatMap(_.cmdOut.map(c => c.valid && !c.ready)))
  io.perf.readContendedDispatch := PopCount(rdSt.flatMap(_.contended.toSeq))
  io.perf.schedulerEmptyCycles := io.SchedulerQueueIsEmpty
  io.perf.readStationCycles := VecInit(rdSt.flatMap(_.residence.toSeq)).reduceTree(_ +& _)
  io.perf.writeStationCycles := VecInit(wrSt.flatMap(_.residence.toSeq)).reduceTree(_ +& _)
  io.perf.readStationSamples := PopCount(rdSt.flatMap(_.cmdOut.map(_.fire)))
  io.perf.writeStationSamples := PopCount(wrSt.flatMap(_.cmdOut.map(_.fire)))
dontTouch(io.SchedulerQueueIsEmpty)

}
