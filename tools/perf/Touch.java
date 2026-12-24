import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.MotionEvent;
import java.io.BufferedReader;
import java.io.FileReader;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Plays a one- or two-finger touch path on the emulator (measure.py: pinch, long press + drag). The shell may inject
 * input but SELinux keeps it from writing /dev/input, and `input` has no second finger, so this runs under
 * app_process as the shell and injects MotionEvents the way `input` does.
 *
 *   app_process -cp /data/local/tmp/perf-touch.dex / Touch <steps file>
 *
 * Each line of the steps file: `<ms to wait after this step> <x0> <y0> [<x1> <y1>]`; `-` for a finger that is up.
 * Finger 0 goes down first and up last.
 */
public class Touch {
    public static void main(String[] args) throws Exception {
        Object manager;
        Method inject;
        try {
            Class<?> global = Class.forName("android.hardware.input.InputManagerGlobal");
            manager = global.getMethod("getInstance").invoke(null);
            inject = global.getMethod("injectInputEvent", InputEvent.class, int.class);
        } catch (ClassNotFoundException e) {
            Class<?> legacy = Class.forName("android.hardware.input.InputManager");
            manager = legacy.getMethod("getInstance").invoke(null);
            inject = legacy.getMethod("injectInputEvent", InputEvent.class, int.class);
        }
        List<String[]> steps = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new FileReader(args[0]))) {
            for (String line; (line = r.readLine()) != null; ) if (!line.trim().isEmpty()) steps.add(line.trim().split("\\s+"));
        }
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[2];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[2];
        for (int i = 0; i < 2; i++) {
            props[i] = new MotionEvent.PointerProperties();
            props[i].id = i;
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].pressure = 1f;
            coords[i].size = 1f;
        }
        int down = 0;
        long downTime = 0;
        for (String[] s : steps) {
            int want = s.length >= 5 && !s[3].equals("-") ? 2 : (s[1].equals("-") ? 0 : 1);
            for (int i = 0; i < Math.min(want, 2); i++) {
                coords[i].x = Float.parseFloat(s[1 + 2 * i]);
                coords[i].y = Float.parseFloat(s[2 + 2 * i]);
            }
            long now = SystemClock.uptimeMillis();
            if (down == 0 && want > 0) {
                downTime = now;
                send(manager, inject, downTime, now, MotionEvent.ACTION_DOWN, 1, props, coords);
                down = 1;
            }
            if (down == 1 && want == 2) {
                send(manager, inject, downTime, now, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, props, coords);
                down = 2;
            }
            if (want == down && down > 0) send(manager, inject, downTime, now, MotionEvent.ACTION_MOVE, down, props, coords);
            if (down == 2 && want < 2) {
                send(manager, inject, downTime, now, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, props, coords);
                down = 1;
            }
            if (down == 1 && want == 0) {
                send(manager, inject, downTime, now, MotionEvent.ACTION_UP, 1, props, coords);
                down = 0;
            }
            SystemClock.sleep(Long.parseLong(s[0]));
        }
    }

    private static void send(Object manager, Method inject, long downTime, long now, int action, int count,
                             MotionEvent.PointerProperties[] props, MotionEvent.PointerCoords[] coords) throws Exception {
        MotionEvent e = MotionEvent.obtain(downTime, now, action, count, props, coords, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0);
        inject.invoke(manager, e, 0); // INJECT_INPUT_EVENT_MODE_ASYNC
        e.recycle();
    }
}
