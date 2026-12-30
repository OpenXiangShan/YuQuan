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
import OpenMc.utils.SRAMTemplate_by

/** Common native-cache data SRAM. One synchronous read or masked-way write per cycle.
  * Used both by the legacy banked cache and the clean prefetch completion store.
  * Data is not reset: validity belongs to the owning tag/controller logic.
  */
class NativeCacheDataArray(sets: Int, ways: Int) extends Module {
  require(sets >= 1 && ways >= 1 && isPow2(sets) && isPow2(ways))
  val io = IO(new Bundle {
    val read = Flipped(Decoupled(UInt(log2Ceil(sets).max(1).W)))
    val write = Flipped(Decoupled(new Bundle {
      val set = UInt(log2Ceil(sets).max(1).W)
      val waymask = UInt(ways.W)
      val data = UInt(512.W)
    }))
    val data = Output(Vec(ways, UInt(512.W)))
  })
  val sram = Module(new SRAMTemplate_by(
    UInt(512.W), set = sets, way = ways, shouldReset = false,
    holdRead = false, singlePort = true
  ))
  sram.io.r.req.valid := io.read.valid
  sram.io.r.req.bits.apply(setIdx = io.read.bits)
  io.read.ready := sram.io.r.req.ready
  sram.io.w.req.valid := io.write.valid
  sram.io.w.req.bits.apply(setIdx = io.write.bits.set, data = io.write.bits.data,
    waymask = io.write.bits.waymask)
  io.write.ready := sram.io.w.req.ready
  io.data := sram.io.r.resp.data
}
