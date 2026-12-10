# YuQuan Simulation Adapter

This directory contains the C++ DFI memory model, address mapping configs, and difftest build hook for co-simulating YuQuan with XiangShan (supporting both **GSIM** and **Verilator**).

The dual-channel AXI wrapper, synchronous clock-enable bridge, APB auto-initializer, and 2-phase DFI command decoder are implemented in Chisel (`../src/main/scala/sim/YuQuanDualChannel.scala`) and compiled directly with XiangShan instead of stitching pre-generated SystemVerilog.

## Contents

- `include/` and `src/dfi/`: C++ DFI handshake FSM, DDR4 model, virtual RAM bridge, and DPI/GSIM C entry points (`include/dfi/yuquan_dpi.h`).
- `config/`: virtual-memory address mapping INI files (`address_mapping_yuquan_dual_rank.ini` is the default MAP3 dual-rank mapping).
- `tests/`: standalone C++ unit tests.
- `Makefile.difftest.mk`: C++ backend hook included by `difftest/Makefile` via `EXTERNAL_MEMORY_BACKEND_MK`.

## Standalone Tests

Run the standalone unit tests from this directory:

```bash
make test
```
