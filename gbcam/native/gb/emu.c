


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

void *sys_timer();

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

void emu_run()
{
	void *timer = sys_timer();
	int delay;
	long long t0, t1;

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
		{
			int submitted = pcm_submit();
			t1 = prof_now_us();
			prof_pcm_us += t1 - t0;
			/* GBCam pacing: none (uncapped). sys_sleep overslept ~10x on
			 * this kernel (measured slp 123ms for a ~12ms request), and
			 * the spin-wait replacement starved other threads (core time
			 * inflated to ~120ms, ~1fps). Run as fast as the core allows;
			 * audio ring overflow drops samples instead of blocking. */
			(void)submitted;
			(void)delay;
			(void)timer;
		}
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












