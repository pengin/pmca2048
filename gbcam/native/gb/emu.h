#ifndef EMU_H
#define EMU_H

void emu_run();
void emu_get_profile(long long *core_us, long long *sound_us, long long *pcm_us, long long *sleep_us, long long *last_delay_us);
void emu_reset();
void emu_pause(int paused);
int emu_paused(void);

#endif


