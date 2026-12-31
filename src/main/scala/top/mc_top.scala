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

import chisel3._
import chisel3.util._
import chisel3.experimental.FlatIO
import java.util.ResourceBundle
import bus.axi4._
import bus.apb3._
import APB._



//IO define
class TOPIO extends Bundle with CacheConst{
    val channelPerf = Output(new OpenMc.sim.ChannelPerfSample)
    // clock and reset
    val bankPolicy = Input(Bool())
    val promoted = Flipped(Valid(UInt(8.W)))
    val bankEvents = Output(Vec(32, new OpenMc.sim.BankIssueEvents))
    val bankView = Output(new OpenMc.sim.PrefetchBankView)
    val prefetchIdle = Output(Bool())
    val prefetchIdleUnsafe = Output(Bool())
    val prefetchStore = new NativeCachePrefetchPort
    val clk = Input(Clock())
    val rst = Input(AsyncReset())
    // axi interface
    val awio = new AXI_AWIO()
    val wio = new AXI_WIO()
    val bio = new AXI_BIO()
    val ario = new AXI_ARIO()
    val rio = new AXI_RIO()
    // dfi interface
    val dfi = new dfiBundle
    // apb interface
    val apb = new APB3
    val mig_phy_done                = Flipped(Bool())
}

class mc_top extends RawModule {
    val io = IO(new TOPIO())
    // APBSlvtop
    val apbslv = Module(new APBSlvtop)
    apbslv.io.apb <> io.apb
    apbslv.io.cclk := io.clk
    apbslv.io.crst := io.rst
    apbslv.io.sen := !apbslv.io.apbDone
    apbslv.io.qen := false.B
    apbslv.io.regio.filterio <> DontCare
    apbslv.io.regio.a2uio <> DontCare
    // core clock
    withClockAndReset (io.clk, io.rst) {

        //parameter transmit
        val AXI_PARAMETER  = AXI2UI_PARAM
        val u_axi2ui = Module(new osmc_axi_top(AXI_PARAMETER))
        val u_filter = Module(new filter_top(BUNDLE_PARAM.ADDR_WIDTH, BUNDLE_PARAM.PRI_WIDTH, BUNDLE_PARAM.TOKEN_WIDTH, BUNDLE_PARAM.DATA_WIDTH, BUNDLE_PARAM.STRB_WIDTH))
        val u_addr_map = Module(new AddrMap())
        val u_cache = Module(new CacheWraper())
        u_cache.io.prefetch <> io.prefetchStore
        u_cache.io.prefetchMode := apbslv.io.regio.filterio.mode === 0.U
        u_cache.io.prefetch.enable := io.prefetchStore.enable && u_cache.io.prefetchMode
        val u_scheduler = Module(new Scheduler())
        val u_scg       = Module(new SCG_V3())
        val u_gwdb      = Module(new GWDB())
        //AXI system
        u_axi2ui.io.awio   <>  io.awio
        u_axi2ui.io.wio    <>  io.wio
        u_axi2ui.io.bio    <>  io.bio
        u_axi2ui.io.ario   <>  io.ario
        u_axi2ui.io.rio    <>  io.rio
        u_axi2ui.io.a2uregio <> apbslv.io.regio.a2uio
        u_axi2ui.io.apb_config_done := apbslv.io.regio.scgio.gen

        u_axi2ui.io.ui_rio.dataFormScg <> u_scg.io.Scg2AxiRddata
        u_axi2ui.io.ui_rio.dataFromCache <> u_cache.io.RdData2AddrMap
        // filter
        u_axi2ui.io.ui_wreq        <> u_filter.io.wreq
        u_axi2ui.io.ui_ario        <> u_filter.io.rcmd
        u_filter.io.ftregio         <> apbslv.io.regio.filterio
        apbslv.io.regio.filterio.wcacheEn := u_filter.io.wcache_en
        apbslv.io.regio.filterio.rcacheEn := u_filter.io.rcache_en
        // addrmap
        u_filter.io.wreq_addrmap      <>  u_addr_map.io.WrReqFromFilter
        u_filter.io.rcmd_addrmap      <>  u_addr_map.io.RdCmdFromFilter
        u_addr_map.io.WrIsToAS        := !u_filter.io.wcache_en
        u_addr_map.io.RdIsToAS        := !u_filter.io.rcache_en
        u_addr_map.io.ADDRMAP         :=  apbslv.io.regio.amapRegio.MEM_ADDR_MAP
        // system cache
        u_addr_map.io.RdCmd2Cache       <> u_cache.io.RdCmdFromAddrMap
        u_addr_map.io.WrCmd2Cache       <> u_cache.io.WrCmdFromAddrMap
        u_addr_map.io.WrData2Cache      <> u_cache.io.WrDataFromAddrMap
        u_cache.io.WrData2AS.ready      := u_cache.io.WrCmd2AS.ready
        //GWDB
        u_gwdb.io.calDone     := apbslv.io.apbDone & io.mig_phy_done
        u_gwdb.io.CmdEnqFromAddrmap    <> u_addr_map.io.WrCmd2AS
        u_gwdb.io.CmdEnqFromCache      <> u_cache.io.WrCmd2AS
        u_gwdb.io.DataEnqFromAddrap    <> u_addr_map.io.WrData2AS
        u_gwdb.io.DataEnqFromCache     <> u_cache.io.WrData2AS
        u_gwdb.io.DeqtoDFI.takeToken   := u_scg.io.globalWdata.wtoken
        u_gwdb.io.DeqtoDFI.ready       := u_scg.io.globalWdata.ready
        u_scg.io.globalWdata.valid     := u_gwdb.io.DeqtoDFI.valid
        u_scg.io.globalWdata.wdata     := u_gwdb.io.DeqtoDFI.wdata
        u_scg.io.globalWdata.wstrb     := u_gwdb.io.DeqtoDFI.wstrb
        //advanced scheduler 
        u_scheduler.io.cmdInWrite.filterCmd   :<>= u_gwdb.io.AddrmapCmd2AS
        u_scheduler.io.cmdInRead.filterCmd   :<>= u_addr_map.io.RdCmd2AS

        u_scheduler.io.cmdInWrite.cacheCmd    :<>= u_gwdb.io.CacheCmd2AS
        u_scheduler.io.cmdInRead.cacheCmd        :<>= u_cache.io.RdCmd2AS  
        u_cache.io.dataFromAS       :<>= u_scg.io.Scg2CacheRddata
        
        // Strict-idle observation only. No new stage/credit in the normal path.
        val prefetchIdle = Module(new OpenMc.sim.McPrefetchIdleMonitor)
        prefetchIdle.io.ar := io.ario.arvalid && io.ario.arready
        prefetchIdle.io.rlast := io.rio.rvalid && io.rio.rready && io.rio.rlast
        prefetchIdle.io.aw.valid := io.awio.awvalid && io.awio.awready
        prefetchIdle.io.aw.bits := io.awio.awlen
        prefetchIdle.io.physicalWrite := u_scg.io.globalWdata.ready
        // Conservative MC-cycle guard also covers the DFI data pipeline and
        // write-to-read/recovery timing. Only speculative permission is delayed.
        prefetchIdle.io.recoveryCycles := apbslv.io.regio.scgio.WL +&
            apbslv.io.regio.scgio.tphyWrlat +& apbslv.io.regio.scgio.tphyWrdata +&
            apbslv.io.regio.scgio.tWR +& apbslv.io.regio.scgio.tWTRS +&
            apbslv.io.regio.scgio.tWTRL +& 8.U
        prefetchIdle.io.maintenanceIdle := u_scg.io.prefetchIdle &&
            u_scheduler.io.SchedulerQueueIsEmpty && apbslv.io.regio.scgio.gen
        prefetchIdle.io.bypass := apbslv.io.regio.filterio.mode === 0.U
        io.bankView.open := u_scg.io.openRowState
        io.bankView.safe := prefetchIdle.io.writesClear && u_scg.io.prefetchIdle &&
            apbslv.io.regio.scgio.gen && apbslv.io.regio.amapRegio.MEM_ADDR_MAP === 3.U
        io.prefetchIdle := prefetchIdle.io.idle
        io.prefetchIdleUnsafe := prefetchIdle.io.unsafe

        // The virtual-channel dispatcher assigns a new ROB token to each UI read.
        // Remember the original ID until that token enters the scheduler.
        val ui = u_axi2ui.io.ui_ario
        val ids = Reg(Vec(1 << BUNDLE_PARAM.TOKEN_WIDTH, UInt(AXI_PARAM.AXI_IDW.W)))
        when(ui.fire) { ids(ui.bits.token) := u_axi2ui.io.uiReadId }
        val rd = u_scheduler.io.cmdInRead.filterCmd
        val id = Mux(ui.fire && ui.bits.token === rd.bits.token, u_axi2ui.io.uiReadId, ids(rd.bits.token))
        u_scheduler.io.hint.valid := io.bankPolicy && id >= OpenMc.sim.PrefetchReadCache.InternalIdBase.U
        u_scheduler.io.hint.bits := id(7, 0)
        u_scheduler.io.promoted := io.promoted
        u_scg.io.hint := u_scheduler.io.outHint
        u_scg.io.promoted := io.promoted
        u_scg.io.ordinaryPending := u_scheduler.io.ordinaryPending
        u_scheduler.io.parked := VecInit(u_scg.io.bankEvents.map(_.specOccupied))
        io.bankEvents := u_scg.io.bankEvents

        io.channelPerf.banks := u_scg.io.bankPerf
        io.channelPerf.scheduler := u_scheduler.io.perf
        io.channelPerf.idle := prefetchIdle.io.idle
        io.channelPerf.unsafe := prefetchIdle.io.unsafe

        //scg
        u_scg.io.dfi                 <> io.dfi
        u_scg.io.scgregio            <> apbslv.io.regio.scgio
        u_scg.io.calDone             :=  apbslv.io.apbDone & io.mig_phy_done
        u_scg.io.SchedulerQueueIsEmpty <> u_scheduler.io.SchedulerQueueIsEmpty
        u_scg.io.schedulerPendingSameRowHit <> u_scheduler.io.pendingSameRowHit
        u_scheduler.io.scgOpenRowState <> u_scg.io.openRowState
        u_scg.io.AsScgCmd zip u_scheduler.io.cmdOut foreach {case (scgCmd, schedulerCmd) =>
            scgCmd.bits.cmdtype      <> schedulerCmd.bits.isRd.asUInt
            scgCmd.bits.adr.rank     <> schedulerCmd.bits.rank
            scgCmd.bits.adr.group    <> schedulerCmd.bits.bg
            scgCmd.bits.adr.bank     <> schedulerCmd.bits.bank
            scgCmd.bits.adr.row      <> schedulerCmd.bits.row
            scgCmd.bits.adr.col      <> schedulerCmd.bits.col
            scgCmd.bits.adr.cmdToken <> schedulerCmd.bits.token
            scgCmd.valid             <> schedulerCmd.valid
            scgCmd.ready             <> schedulerCmd.ready
        }


        
    }
}
