package android.app;

import android.os.Binder;

/** Compile-time copy of the hidden framework class. */
public abstract class TaskStackListener extends Binder {
    public void onTaskStackChanged() {
    }

    /** From Android 10 on. */
    public void onTaskMovedToFront(ActivityManager.RunningTaskInfo task) {
    }
}
