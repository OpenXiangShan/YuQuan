#!/usr/bin/env bash
set -euo pipefail
# Run from the XiangShan worktree root. Use independent directories per variant.
tmp=${1:-$PWD/build/rlp-test}
for mode in 0 tag 1; do
  enabled=0; tagged=1
  if [[ $mode == 1 ]]; then enabled=1; fi
  if [[ $mode == 0 ]]; then tagged=0; fi
  dir=$tmp/$mode
  mkdir -p "$dir"
  XS_RLP_QOS=$mode mill -i 'YuQuan[].runMain' EmitRlpStation --target-dir "$dir"
  verilator --cc --exe --build -j 6 --top-module CmdStation --Mdir "$dir/obj" \
    -CFLAGS "-DENABLED=$enabled -DTAGGED=$tagged" "$dir"/{AgeDetector,CmdStation}.sv "$PWD/YuQuan/src/test/rlp/station.cpp"
  "$dir/obj/VCmdStation"
  XS_RLP_QOS=$mode mill -i 'YuQuan[].runMain' EmitRlpController --split-verilog --target-dir "$dir/mc"
  verilator --cc --exe --build -j 6 -Wno-UNSIGNED --top-module osmc_axi_read --Mdir "$dir/axi" \
    -CFLAGS "-DENABLED=$tagged" -y "$dir/mc" "$dir/mc/osmc_axi_read.sv" "$PWD/YuQuan/src/test/rlp/axi.cpp"
  "$dir/axi/Vosmc_axi_read"
done
