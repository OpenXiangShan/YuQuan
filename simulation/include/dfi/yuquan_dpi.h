/***************************************************************************************
* Copyright (c) 2026 Beijing Institute of Open Source Chip (BOSC)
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

#ifndef YUQUAN_DFI_YUQUAN_DPI_H_
#define YUQUAN_DFI_YUQUAN_DPI_H_

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

void yuquan_dfi_reset(uint32_t channel);

void yuquan_dfi_cycle(uint32_t channel, uint32_t frequency, uint32_t ctrlupd_req, uint32_t lp_req,
                      uint32_t cmd_valid, uint32_t cmd_kind, uint32_t cmd_rank, uint32_t cmd_bank,
                      uint64_t cmd_arg0, uint64_t cmd_arg1, uint32_t rddata_en, uint32_t wrdata_en,
                      uint32_t wrdata_mask, uint64_t wrdata0, uint64_t wrdata1, uint64_t wrdata2,
                      uint64_t wrdata3, uint64_t *rddata0, uint64_t *rddata1, uint64_t *rddata2,
                      uint64_t *rddata3, uint32_t *rddata_valid, uint32_t *rddata_dbi,
                      uint32_t *ctrlupd_ack, uint32_t *ctrlupd_ack2, uint32_t *lp_ack);

uint8_t yuquan_checked_preload(uint8_t profile);
bool yuquan_preload_done(void);
uint8_t yuquan_preload_done_u8(void);

#ifdef __cplusplus
}
#endif

#endif  // YUQUAN_DFI_YUQUAN_DPI_H_
