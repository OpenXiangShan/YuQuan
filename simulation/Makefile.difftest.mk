# YuQuan memory-controller backend for difftest (Verilator and GSIM).

override YUQUAN_ADAPTER_MK := $(abspath $(lastword $(MAKEFILE_LIST)))
override YUQUAN_ADAPTER_DIR := $(patsubst %/,%,$(dir $(YUQUAN_ADAPTER_MK)))

ifeq ($(WITH_EXTERNAL_MEMORY_BACKEND),1)
ifneq ($(strip $(XS_RLP_EXPECT)),)
SIM_CXXFLAGS += -DYUQUAN_RLP_EXPECT=$(XS_RLP_EXPECT)
endif
YUQUAN_ADDRESS_MAPPING ?= $(YUQUAN_ADAPTER_DIR)/config/address_mapping_yuquan_dual_rank.ini
SIM_CXXFILES += $(shell find $(YUQUAN_ADAPTER_DIR)/src/dfi -name "*.cpp")
SIM_CXXFLAGS += -DYUQUAN_DFI_CHANNELS=2 -I$(YUQUAN_ADAPTER_DIR)/include
SIM_CXXFLAGS += -DYUQUAN_ADDRESS_MAPPING=\\\"$(YUQUAN_ADDRESS_MAPPING)\\\"
endif
