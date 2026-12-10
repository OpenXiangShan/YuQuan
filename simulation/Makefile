CXX ?= c++
CXXFLAGS ?= -O2 -g
CXXFLAGS += -std=c++17 -Wall -Wextra -Werror -Iinclude
BUILD_DIR ?= build

TESTS := address_mapping_test fixed_fifo_test virtual_ram_test
TEST_BINS := $(addprefix $(BUILD_DIR)/,$(TESTS))
HEADERS := $(shell find include -name "*.h")

.PHONY: all test clean

all: $(TEST_BINS)

test: $(TEST_BINS)
	@set -e; for test_bin in $(TEST_BINS); do ./$$test_bin; done

$(BUILD_DIR):
	mkdir -p $@

$(BUILD_DIR)/address_mapping_test: tests/address_mapping_test.cpp src/dfi/address_mapping.cpp $(HEADERS) | $(BUILD_DIR)
	$(CXX) $(CXXFLAGS) $(filter %.cpp,$^) -o $@

$(BUILD_DIR)/fixed_fifo_test: tests/fixed_fifo_test.cpp $(HEADERS) | $(BUILD_DIR)
	$(CXX) $(CXXFLAGS) $(filter %.cpp,$^) -o $@

$(BUILD_DIR)/virtual_ram_test: tests/virtual_ram_test.cpp src/dfi/virtual_ram.cpp src/dfi/ddr4_model.cpp src/dfi/address_mapping.cpp $(HEADERS) | $(BUILD_DIR)
	$(CXX) $(CXXFLAGS) $(filter %.cpp,$^) -o $@

clean:
	rm -rf $(BUILD_DIR)
