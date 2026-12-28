#!/usr/bin/env python3
"""Plays 2048.gb in PyBoy and checks merging, scoring and the win/continue flow.

    pip install pyboy && python3 tests/test_game.py 2048.gb
"""
import sys
from pyboy import PyBoy

# Addresses from constants.asm
GRID, SCORE, GAMEOVER, CONTINUING = 0xC800, 0xFFB0, 0xFFB8, 0xFFB9

gb = PyBoy(sys.argv[1], window="null", sound_emulated=False)
gb.set_emulation_speed(0)
mem = gb.memory


def press(button, wait=90):
    gb.button_press(button)
    gb.tick(4)
    gb.button_release(button)
    gb.tick(wait)


def set_grid(cells):
    for i, v in enumerate(cells):
        mem[GRID + i] = v


def check(got, want, what):
    print("ok   " if got == want else "FAIL ", what, "" if got == want else f"got {got}, want {want}")
    if got != want:
        sys.exit(1)


def make_2048():
    set_grid([10, 10] + [0] * 14)
    press("left")


gb.tick(120)
press("start", 240)
check(sum(1 for i in range(16) if mem[GRID + i]), 2, "a new game starts with two tiles")

set_grid([1, 1] + [0] * 14)
press("left")
check(mem[GRID], 2, "2 + 2 merges into 4")
check(mem[SCORE + 2], 0x04, "the score is increased by 4")

make_2048()
check(mem[GAMEOVER], 2, "making 2048 wins")
press("select")
check((mem[GAMEOVER], mem[CONTINUING]), (0, 1), "SELECT continues the game")
make_2048()
check(mem[GAMEOVER], 0, "no second win while continuing")

# Merging the 5s leaves one gap; the new tile fills it and no move is left.
set_grid([3, 4, 3, 4, 4, 3, 4, 3, 3, 4, 3, 4, 6, 7, 5, 5])
press("left")
check(mem[GAMEOVER], 1, "a full grid without moves is game over")
press("start", 240)
check((mem[GAMEOVER], mem[CONTINUING]), (0, 0), "START begins a new game")
make_2048()
check(mem[GAMEOVER], 2, "the new game can be won again")  # issue #12
gb.stop(save=False)
print("PASS")
