A gameboy port of the game 2048.

![screenshot](http://sanqui.rustedlogic.net/etc/2048-gb-title.png)
![screenshot](http://sanqui.rustedlogic.net/etc/2048-gb-screenshot2.png)

You can play the original here: http://gabrielecirulli.github.io/2048/

You'll need rgbds to assemble this: https://github.com/bentley/rgbds

Then just do `make clean && make`.

*Or download the assembled ROM* (may not be the latest build):
http://sanqui.rustedlogic.net/etc/2048.gb

Port (or, more precisely, clone) by Sanqui (Sanky).
All graphics in this version were redrawn from scratch (see `gfx/make_gfx.py` and `MODIFIED.md`);
the original tile graphics (by beware and GOMF) are no longer included.
The new graphics (`gfx/`) are dedicated to the public domain under CC0 1.0 (see `gfx/LICENSE-CC0.txt`);
the game code remains under the zlib License (`LICENSE`).

Recommended emulators: [bgb](http://bgb.bircd.org/), [gambatte](https://github.com/sinamas/gambatte)
