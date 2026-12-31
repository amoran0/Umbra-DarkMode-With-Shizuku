package com.home.umbra;

import android.os.Bundle;
import com.home.umbra.IBarIcons;

/** Runs as the shell user, inside a process started by Shizuku. */
interface IDarkService {
    void destroy() = 16777114; // Reserved by Shizuku

    Bundle status(int userId) = 1;
    void setNight(boolean on) = 2;
    void setMaster(int userId, boolean on) = 3;
    void setOverride(int userId, String pkg, int mode) = 4;
    /** What to do as apps come to the front. legacy: also use the device-wide force dark property. */
    void setFrontRules(int userId, boolean legacy, in List<String> leave, in List<String> chosen, in List<String> light, in List<String> watch, in List<String> start, in List<String> unsure) = 5;
    void forceStop(int userId, String pkg) = 6;
    /** How to make the clock and battery readable over an app that the system has darkened. */
    void setBarIcons(int userId, IBarIcons icons) = 7;
}
