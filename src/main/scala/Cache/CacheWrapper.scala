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
import OpenMc.utils._

class WriteCombineBuf extends CacheModule {
    val io = IO(new Bundle {
        // req from main pipe
        val mpMissReq = Flipped(Decoupled(new WCBReqBundle)) 

        // TODO: add search WCB logic 
        val mpSearchReq = Flipped(Decoupled(new SplitCmdIO{ val CmdType = Output(Bool())}))
        val mpOverwrite = Flipped(Decoupled(new WrDataIO))
        val isMatch = Output(Bool())
        val isMatchData = Output(UInt(CacheLineBits.W))

        // req to AS 
        val asReq = Decoupled(new SplitCmdIO)
        val asData = Decoupled(new WrDataIO)
    })

    io.mpMissReq.ready := true.B 
    io.mpSearchReq.ready := true.B 
    io.mpOverwrite.ready := true.B 
    io.isMatch := false.B 
    io.isMatchData := 0.U
    io.asReq.valid := false.B 
    io.asData.valid := false.B 
}

class MissRegister extends CacheModule {
    val io = IO(new Bundle {
        // req from main pipe
        val mpReq = Flipped(Decoupled(new MSHRInfo))

        // req to AS 
       val asReq = Decoupled(new SplitCmdIO{val mshrID = Input(UInt(log2Up(nMissEntries).W))})
        
        // data from as 
        val asRetData = Flipped(Decoupled(UInt(BUNDLE_PARAM.DATA_WIDTH.W)))
        //val asRetToken = Flipped(Decoupled(UInt(token_width.W)))
        val asRetToken = Flipped(Decoupled(UInt(log2Up(nMissEntries).W))) 

        // req to refill pipeline 
        val rpReq = Decoupled(new MSHRInfo{ val rdata = UInt(BUNDLE_PARAM.DATA_WIDTH.W)})
    })

    io.mpReq.ready := true.B
    io.asReq.valid := false.B 
    io.asRetData.ready := true.B 
    io.asRetToken.ready := true.B 
    io.rpReq.valid := false.B 
}

sealed class CacheWraperIO extends CacheBundle {
    val prefetch = new NativeCachePrefetchPort
    val prefetchMode = Input(Bool())
    // Interface With AddrMap
    val RdCmdFromAddrMap = Flipped(Decoupled(new SplitCmdIO))
    val RdData2AddrMap = Decoupled(new RdDataIO)
    val WrCmdFromAddrMap = Flipped(Decoupled(new SplitCmdIO))
    val WrDataFromAddrMap = Flipped(Decoupled(new WrDataIO))

    // Interface With AS
    val RdCmd2AS = Decoupled(new SplitCmdIO(cTokenLen))
    val dataFromAS = Flipped(Decoupled(new RdDataIO(cTokenLen)))
    val WrCmd2AS = Decoupled(new SplitCmdIO)
    val WrData2AS = Decoupled(new WrDataIO)
}

class CacheWraper extends CacheModule {
    val io = FlatIO(new CacheWraperIO)

    val requestQueue = Module(new RequestQueue(qDepth = 1))
    val mainPipe = Module(new MainPipe_by)
    val refillPipe = Module(new RefillPipe_by) 
    val writeCombineBuf = Module(new WCB_by(wcb_depth = 1))
    val missRegister = Module(new MSHR_by(mshr_depth = 1))

    require(Banks == 1, "Shared prefetch array currently supports the native single bank")
    val sharedArray = Module(new SharedNativeCacheArray(BankSets, Ways))
    sharedArray.io.prefetch <> io.prefetch

    requestQueue.io.RdCmdFromAddrMap <> io.RdCmdFromAddrMap
    requestQueue.io.WrCmdFromAddrMap <> io.WrCmdFromAddrMap
    requestQueue.io.WrDataFromAddrMap <> io.WrDataFromAddrMap
    
    mainPipe.io.RequestCmd <> requestQueue.io.RequestCmd
    mainPipe.io.RequestwData <> requestQueue.io.RequestwData
    val empty = mainPipe.io.empty
    // TODO MainPipe Interface with WCB
    // TODO MainPipe Interface with MSHR
    writeCombineBuf.io.mpSearchReq <> mainPipe.io.searchReq
    mainPipe.io.conflictWCB := writeCombineBuf.io.isMatch
    mainPipe.io.conflictWCBData := writeCombineBuf.io.isMatchData
    writeCombineBuf.io.mpMissReq <> mainPipe.io.wcbReq
    writeCombineBuf.io.clearConflict <> mainPipe.io.clearConflict

    //refillPipe.io.rdDataFromAS <> io.RdDataFromAS
    // TODO RefillPipe Interface with MSHR
    missRegister.io.mpReq <> mainPipe.io.mshrReq
    refillPipe.io.mshrRefillReq <> missRegister.io.rpReq
    io.RdCmd2AS <> missRegister.io.asReq
    io.WrCmd2AS <> writeCombineBuf.io.asReq
    io.WrData2AS <> writeCombineBuf.io.asData
    io.dataFromAS <> missRegister.io.dataFromAS
    
    // Arbitrate rdData and dataWrite and tagWrite 
    val rdDataArb = Module(new Arbiter(new RdDataIO, 2))
    rdDataArb.io.in(0) <> refillPipe.io.rdData2AddrMap
    rdDataArb.io.in(1) <> mainPipe.io.rdData2AddrMap
    io.RdData2AddrMap <> rdDataArb.io.out

    val tagWriteArb = Module(new Arbiter(new TagWriteReq_by, 2))
    tagWriteArb.io.in(0) <> refillPipe.io.tagWriteBus.req
    tagWriteArb.io.in(1) <> mainPipe.io.tagWriteBus.req

    val dataWriteArb = Module(new Arbiter(new DataWriteReq_by, 2))
    dataWriteArb.io.in(0) <> refillPipe.io.dataWriteBus.req
    dataWriteArb.io.in(1) <> mainPipe.io.dataWriteBus.req

    // Bypass mode leaves the original native pipeline inactive. Its S1 has
    // an unconditional read-valid, so mask that idle activity, not normal work.
    sharedArray.io.normalTagRead.valid := mainPipe.io.tagReadBus.req.valid && !io.prefetchMode
    sharedArray.io.normalTagRead.bits := mainPipe.io.tagReadBus.req.bits.set
    mainPipe.io.tagReadBus.req.ready := sharedArray.io.normalTagRead.ready
    sharedArray.io.normalTagWrite.valid := tagWriteArb.io.out.valid
    sharedArray.io.normalTagWrite.bits.set := tagWriteArb.io.out.bits.set
    sharedArray.io.normalTagWrite.bits.waymask := tagWriteArb.io.out.bits.waymask
    sharedArray.io.normalTagWrite.bits.data := tagWriteArb.io.out.bits.wdata.asTypeOf(sharedArray.io.normalTagWrite.bits.data)
    tagWriteArb.io.out.ready := sharedArray.io.normalTagWrite.ready
    sharedArray.io.normalDataRead.valid := mainPipe.io.dataReadBus.req.valid && !io.prefetchMode
    sharedArray.io.normalDataRead.bits := mainPipe.io.dataReadBus.req.bits.set
    mainPipe.io.dataReadBus.req.ready := sharedArray.io.normalDataRead.ready
    sharedArray.io.normalDataWrite.valid := dataWriteArb.io.out.valid
    sharedArray.io.normalDataWrite.bits.set := dataWriteArb.io.out.bits.set
    sharedArray.io.normalDataWrite.bits.waymask := dataWriteArb.io.out.bits.waymask
    sharedArray.io.normalDataWrite.bits.data := dataWriteArb.io.out.bits.wdata
    dataWriteArb.io.out.ready := sharedArray.io.normalDataWrite.ready
    mainPipe.io.tagReadBus.resp := sharedArray.io.normalTagResponse.asTypeOf(new TagReadResult)
    mainPipe.io.dataReadBus.resp.dataWays := sharedArray.io.normalDataResponse

}
