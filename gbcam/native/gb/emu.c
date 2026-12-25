


#include "defs.h"
#include "regs.h"
#include "hw.h"
#include "cpu.h"
#include "mem.h"
#include "lcd.h"
#include "rc.h"
#include "rtc.h"
#include "sys.h"
#include "sound.h"
#include "cpu.h"


static int framelen = 16743;
static int framecount;
static int paused;

rcvar_t emu_exports[] =
{
	RCV_INT("framelen", &framelen, ""),
	RCV_INT("framecount", &framecount, ""),
	RCV_END
};



void emu_pause(int dopause) {
	paused = dopause;
}

int emu_paused(void) {
	return paused;
}

void emu_init()
{
	
}


/*
 * emu_reset is called to initialize the state of the emulated
 * system. It should set cpu registers, hardware registers, etc. to
 * their appropriate values at powerup time.
 */

void emu_reset()
{
	hw_reset();
	lcd_reset();
	cpu_reset();
	mbc_reset();
	sound_reset();
	mem_mapbootrom();
}





void emu_step()
{
	cpu_emulate(cpu.lcdc);
}



/* This mess needs to be moved to another module; it's just here to
 * make things work in the mean time. */

void sys_sleep(int us);
int vid_paced(void); /* frontend.c: nonzero if presenting frames blocks */

/* GBCam profiling: accumulated microseconds per subsystem (emu thread only). */
#include <sys/time.h>
#include <sched.h>
static long long prof_core_us = 0;
static long long prof_sound_us = 0;
static long long prof_pcm_us = 0;
static long long prof_sleep_us = 0;
static long long prof_last_delay_us = 0;

static long long prof_now_us(void)
{
	struct timeval tv;
	gettimeofday(&tv, 0);
	return (long long)tv.tv_sec * 1000000LL + (long long)tv.tv_usec;
}

void emu_get_profile(long long *core_us, long long *sound_us, long long *pcm_us,
		     long long *sleep_us, long long *last_delay_us)
{
	*core_us = prof_core_us;
	*sound_us = prof_sound_us;
	*pcm_us = prof_pcm_us;
	*sleep_us = prof_sleep_us;
	*last_delay_us = prof_last_delay_us;
}

/* GBCam pacing. While frames go to the native window, locking its buffer
 * blocks and keeps the speed, so nothing is done here (sleeping on top of it
 * hurt: sys_sleep overslept ~10x on this kernel, 123ms for a ~12ms request,
 * and a spin-wait starved other threads). Without a window (Java bitmap
 * fallback) nothing blocks, so sleep until an absolute deadline: an overslept
 * frame is made up by running the next ones without sleeping. */
static void pace(long long *deadline)
{
	long long now = prof_now_us(), delay;

	if (vid_paced())
	{
		*deadline = now;
		return;
	}
	*deadline += framelen;
	delay = *deadline - now;
	if (delay < -500000 || delay > 500000) /* too far behind, or clock changed */
	{
		*deadline = now;
		return;
	}
	if (delay <= 0) return;
	sys_sleep((int)delay);
	prof_sleep_us += prof_now_us() - now;
	prof_last_delay_us = delay;
}

void emu_run()
{
	long long t0, t1, deadline = prof_now_us();

	vid_begin();
	lcd_begin();
	for (;;)
	{
		t0 = prof_now_us();
		cpu_emulate(2280);
		while (R_LY > 0 && R_LY < 144)
			emu_step();
		t1 = prof_now_us();
		prof_core_us += t1 - t0;

		vid_end();
		rtc_tick();
		t0 = prof_now_us();
		sound_mix();
		t1 = prof_now_us();
		prof_sound_us += t1 - t0;
		t0 = prof_now_us();
		pcm_submit();
		t1 = prof_now_us();
		prof_pcm_us += t1 - t0;
		pace(&deadline);
		doevents();
		if (paused) return;
		vid_begin();
		if (framecount) { if (!--framecount) die("finished\n"); }
		t0 = prof_now_us();
		if (!(R_LCDC & 0x80))
			cpu_emulate(32832);

		while (R_LY > 0) /* wait for next frame */
			emu_step();
		t1 = prof_now_us();
		prof_core_us += t1 - t0;
	}
}












