# Builds with RGBDS 1.0.x (ported from the 2015 original)
all: 2048.gb

2048.o: 2048.asm constants.asm gfx/sprites.2bpp gfx/tiles.2bpp gfx/title.2bpp gfx/title_tilemap.inc
	rgbasm -p 0xff -o 2048.o 2048.asm

2048.gb: 2048.o
	rgblink -p 0xff -n 2048.sym -m 2048.map -o $@ $<
	rgbfix -jv -l 0x33 -m 0x03 -p 0xff -r 1 -t "2048-gb" $@

clean:
	rm -f 2048.o 2048.gb 2048.sym 2048.map
