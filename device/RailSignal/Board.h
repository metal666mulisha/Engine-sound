// small types used by RailSignal.ino (kept in a header so Arduino's auto-prototypes can see them)
#pragma once
#include <stdint.h>
struct Btn { int pin; bool down = false; uint32_t t0 = 0; bool held = false; };
