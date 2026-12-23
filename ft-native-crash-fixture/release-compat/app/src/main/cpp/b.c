#include <stdint.h>
__attribute__((noinline)) static int fixture_b_fault(volatile uint8_t *page) {
    *page = 7;
    return *page;
}
__attribute__((noinline,visibility("default"))) int fixture_b_dispatch(volatile uint8_t *page) {
    int result = fixture_b_fault(page);
    __asm__ volatile("" : "+r"(result));
    return result;
}
