# YuQuan Simulation Adapter

This directory contains the simulation-only adapter between XiangShan, YuQuan, and difftest. It is kept alongside the YuQuan sources so the controller RTL and its simulation backend can be versioned together.

Contents:

- `rtl/`: AXI and DFI wrapper RTL.
- `include/` and `src/dfi/`: DFI model and DPI integration.
- `config/`: virtual-memory address mappings.
- `tests/`: standalone DFI unit tests.

The difftest build loads `Makefile.difftest.mk` through its generic `EXTERNAL_MEMORY_BACKEND_MK` hook. The normal XiangShan build sets that hook and the YuQuan paths automatically. `Makefile.difftest.mk` also derives standalone defaults from its own location.

Run the standalone tests from this directory:

```bash
make test
```
