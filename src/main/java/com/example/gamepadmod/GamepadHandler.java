package com.example.gamepadmod;

import java.awt.GraphicsEnvironment;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.Robot;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.util.HashMap;
import java.util.Map;

import net.java.games.input.Component;
import net.java.games.input.Controller;
import net.java.games.input.ControllerEnvironment;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.MovementInput;
import net.minecraftforge.client.event.InputUpdateEvent;
import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.Display;

/**
 * Раскладка:
 *  Левый стик      - движение            Правый стик     - камера
 *  A               - прыжок              B (держать)     - красться
 *  RT              - бить / ломать       LT              - использовать / ставить
 *  LB / RB         - слот хотбара -/+    L3              - спринт (до остановки)
 *  X               - предмет в левую руку Y              - инвентарь
 *  D-pad вверх     - вид камеры (F5)     D-pad вниз      - выбросить предмет
 *  Start           - пауза
 *
 * В меню/инвентаре:
 *  Левый стик - курсор, A - ЛКМ, X - ПКМ, LB+A - шифт-клик,
 *  правый стик вверх/вниз - прокрутка, B / Y - закрыть (Esc).
 */
@Mod.EventBusSubscriber(modid = GamepadMod.MODID, value = Side.CLIENT)
public class GamepadHandler {

    private static final Logger LOG = LogManager.getLogger(GamepadMod.MODID);

    /** Выставляется из GamepadMod.preInit. */
    public static File configFile;

    // логические кнопки
    private static final int A = 0, B = 1, X = 2, Y = 3, LB = 4, RB = 5, START = 6, L3 = 7, UP = 8, DOWN = 9, N = 10;

    // ---- настройки (из конфига) ----
    private static float deadzone = 0.2F;
    private static float lookSpeed = 1500F;
    private static float cursorSpeed = 900F;
    private static float triggerThreshold = 0.3F;

    private static String sLX, sLY, sRX, sRY, sLT, sRT;
    private static int bA, bB, bX, bY, bLB, bRB, bStart, bL3;

    // ---- состояние ----
    private static boolean initDone, enabled;
    private static Controller pad;
    private static final Map<String, Component> COMPS = new HashMap<String, Component>();

    private static final boolean[] PREV = new boolean[N];

    private static volatile float moveX, moveY; // moveY > 0 = вперёд, moveX > 0 = вправо
    private static volatile boolean jump, sneak;

    private static long lastNanos;
    private static boolean prevLT, prevRT, sprintOn, sprintDown;

    // меню (через java.awt.Robot)
    private static Robot robot;
    private static boolean robotFailed;
    private static int heldMask = 0;
    private static boolean shiftHeld;
    private static double accX, accY, scrollAcc;

    // ---------------------------------------------------------------- инициализация

    private static void init() {
        initDone = true;
        try {
            Controller[] all = ControllerEnvironment.getDefaultEnvironment().getControllers();
            LOG.info("Найдено устройств ввода: {}", all.length);
            for (Controller c : all) {
                LOG.info(" - {} ({})", c.getName(), c.getType());
            }

            Controller best = null;
            for (Controller c : all) {
                if (c.getType() == Controller.Type.GAMEPAD) { best = c; break; }
            }
            if (best == null) {
                for (Controller c : all) {
                    if (c.getType() == Controller.Type.STICK) { best = c; break; }
                }
            }
            if (best == null) {
                LOG.warn("Геймпад не найден. Подключите его до запуска игры.");
                return;
            }

            pad = best;
            for (Component c : pad.getComponents()) {
                String id = c.getIdentifier().getName().toLowerCase();
                COMPS.put(id, c);
                LOG.info("   компонент: id='{}' name='{}'", id, c.getName());
            }

            loadConfig(pad.getName());
            enabled = true;
            LOG.info("Используется геймпад: {}", pad.getName());
        } catch (Throwable t) {
            LOG.error("Не удалось инициализировать JInput, мод отключён", t);
        }
    }

    private static void loadConfig(String padName) {
        Configuration cfg = new Configuration(configFile != null ? configFile : new File("config/gamepadmod.cfg"));
        cfg.load();

        String profile = cfg.getString("profile", "general", "auto", "auto, xbox или ps4 (определяет раскладку кнопок по умолчанию)")
                .trim().toLowerCase();
        if (profile.equals("auto")) {
            String n = padName.toLowerCase();
            boolean ps = n.contains("wireless controller") || n.contains("dualshock") || n.contains("dualsense")
                    || n.contains("playstation") || n.contains("ps4") || n.contains("ps5");
            profile = ps ? "ps4" : "xbox";
        }
        boolean ps = profile.equals("ps4");

        deadzone = cfg.getFloat("deadzone", "general", 0.2F, 0.05F, 0.9F, "Мёртвая зона стиков");
        lookSpeed = cfg.getFloat("lookSpeed", "general", 1500F, 100F, 10000F, "Скорость камеры");
        cursorSpeed = cfg.getFloat("cursorSpeed", "general", 900F, 100F, 5000F, "Скорость курсора в меню (пикс/сек)");
        triggerThreshold = cfg.getFloat("triggerThreshold", "general", 0.3F, 0.05F, 0.95F, "Порог срабатывания триггеров");

        // Оси: имя компонента из лога (x, y, z, rx, ry, rz ...). Суффикс + или - для триггера на общей оси (например z+ / z-).
        sLX = str(cfg, "axisLeftX", "x");
        sLY = str(cfg, "axisLeftY", "y");
        sRX = str(cfg, "axisRightX", ps ? "z" : "rx");
        sRY = str(cfg, "axisRightY", ps ? "rz" : "ry");
        sLT = str(cfg, "axisLT", ps ? "rx" : "z+");
        sRT = str(cfg, "axisRT", ps ? "ry" : "z-");

        // Кнопки: номера из лога
        bA = num(cfg, "buttonA", ps ? 1 : 0);
        bB = num(cfg, "buttonB", ps ? 2 : 1);
        bX = num(cfg, "buttonX", ps ? 0 : 2);
        bY = num(cfg, "buttonY", 3);
        bLB = num(cfg, "buttonLB", 4);
        bRB = num(cfg, "buttonRB", 5);
        bStart = num(cfg, "buttonStart", ps ? 9 : 7);
        bL3 = num(cfg, "buttonL3", ps ? 10 : 8);

        if (cfg.hasChanged()) cfg.save();
    }

    private static String str(Configuration cfg, String key, String def) {
        String v = cfg.getString(key, "mapping", "", "Пусто = по умолчанию для профиля (" + def + ")").trim().toLowerCase();
        return v.isEmpty() ? def : v;
    }

    private static int num(Configuration cfg, String key, int def) {
        try {
            return Integer.parseInt(str(cfg, key, Integer.toString(def)));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    // ---------------------------------------------------------------- чтение геймпада

    private static boolean pollPad() {
        if (pad == null) return false;
        if (!pad.poll()) {
            LOG.warn("Геймпад отключён");
            pad = null;
            return false;
        }
        return true;
    }

    private static String baseName(String spec) {
        char last = spec.charAt(spec.length() - 1);
        return (last == '+' || last == '-') ? spec.substring(0, spec.length() - 1) : spec;
    }

    private static float axis(String spec) {
        if (spec == null || spec.isEmpty()) return 0F;
        Component c = COMPS.get(baseName(spec));
        return c == null ? 0F : c.getPollData();
    }

    private static boolean trigger(String spec) {
        if (spec == null || spec.isEmpty()) return false;
        float v = axis(spec);
        return spec.endsWith("-") ? v < -triggerThreshold : v > triggerThreshold;
    }

    private static boolean button(int idx) {
        Component c = COMPS.get(Integer.toString(idx));
        return c != null && c.getPollData() > 0.5F;
    }

    private static float pov() {
        Component c = COMPS.get("pov");
        return c == null ? 0F : c.getPollData();
    }

    private static float dz(float v) {
        float a = Math.abs(v);
        if (a < deadzone) return 0F;
        return Math.signum(v) * (a - deadzone) / (1F - deadzone);
    }

    // ---------------------------------------------------------------- кадр

    @SubscribeEvent
    public static void onRender(TickEvent.RenderTickEvent e) {
        if (e.phase != TickEvent.Phase.START) return;
        if (!initDone) init();
        if (!enabled) return;

        Minecraft mc = Minecraft.getMinecraft();

        long now = System.nanoTime();
        float dt = lastNanos == 0 ? 0F : Math.min((now - lastNanos) / 1_000_000_000F, 0.1F);
        lastNanos = now;

        if (!Display.isActive() || !pollPad()) {
            neutral(mc);
            return;
        }

        boolean[] down = new boolean[N];
        down[A] = button(bA);
        down[B] = button(bB);
        down[X] = button(bX);
        down[Y] = button(bY);
        down[LB] = button(bLB);
        down[RB] = button(bRB);
        down[START] = button(bStart);
        down[L3] = button(bL3);
        float p = pov();
        down[UP] = p > 0.1F && p < 0.4F;     // UP_LEFT, UP, UP_RIGHT
        down[DOWN] = p > 0.6F && p < 0.9F;   // DOWN_RIGHT, DOWN, DOWN_LEFT

        boolean[] edge = new boolean[N];
        for (int i = 0; i < N; i++) {
            edge[i] = down[i] && !PREV[i];
            PREV[i] = down[i];
        }

        float lx = dz(axis(sLX));
        float ly = dz(axis(sLY));
        float rx = dz(axis(sRX));
        float ry = dz(axis(sRY));
        boolean lt = trigger(sLT);
        boolean rt = trigger(sRT);

        if (mc.currentScreen != null) {
            handleScreen(mc, lx, ly, ry, dt, down, edge);
        } else if (mc.player != null && mc.world != null) {
            releaseRobot();
            handleGame(mc, lx, ly, rx, ry, dt, lt, rt, edge);
        } else {
            neutral(mc);
        }
    }

    // ---------------------------------------------------------------- игра

    private static void handleGame(Minecraft mc, float lx, float ly, float rx, float ry, float dt,
                                   boolean lt, boolean rt, boolean[] edge) {
        EntityPlayerSP p = mc.player;

        moveX = lx;
        moveY = -ly;
        jump = PREV[A];
        sneak = PREV[B];

        // камера (квадратичная кривая)
        if (rx != 0 || ry != 0) {
            float cx = Math.copySign(rx * rx, rx);
            float cy = Math.copySign(ry * ry, ry);
            p.turn(cx * lookSpeed * dt, -cy * lookSpeed * dt);
        }

        // атака / использование
        if (rt != prevRT) {
            press(mc.gameSettings.keyBindAttack, rt);
            prevRT = rt;
        }
        if (lt != prevLT) {
            press(mc.gameSettings.keyBindUseItem, lt);
            prevLT = lt;
        }

        // хотбар
        int sel = p.inventory.currentItem;
        if (edge[LB]) sel = (sel + 8) % 9;
        if (edge[RB]) sel = (sel + 1) % 9;
        p.inventory.currentItem = sel;

        // одиночные действия
        if (edge[X]) tap(mc.gameSettings.keyBindSwapHands);
        if (edge[Y]) tap(mc.gameSettings.keyBindInventory);
        if (edge[UP]) mc.gameSettings.thirdPersonView = (mc.gameSettings.thirdPersonView + 1) % 3;
        if (edge[DOWN]) tap(mc.gameSettings.keyBindDrop);
        if (edge[START]) mc.displayInGameMenu();

        // спринт: L3 включает, пока стик отклонён вперёд
        if (edge[L3]) sprintOn = !sprintOn;
        if (sprintOn && moveY < 0.1F) sprintOn = false;
        boolean wantSprint = sprintOn && moveY > 0.8F;
        if (wantSprint != sprintDown) {
            setDown(mc.gameSettings.keyBindSprint, wantSprint);
            sprintDown = wantSprint;
        }
    }

    /** Аналоговое движение. Вызывается каждый тик после обычного ввода с клавиатуры. */
    @SubscribeEvent
    public static void onInput(InputUpdateEvent e) {
        if (!enabled || Minecraft.getMinecraft().currentScreen != null) return;
        MovementInput in = e.getMovementInput();

        if (sneak) in.sneak = true;
        if (jump) in.jump = true;

        if (moveX != 0 || moveY != 0) {
            float slow = in.sneak ? 0.3F : 1F;
            in.moveStrafe = -moveX * slow;   // в 1.12.2 влево = плюс
            in.moveForward = moveY * slow;
            in.forwardKeyDown = moveY > 0.1F;
            in.backKeyDown = moveY < -0.1F;
            in.leftKeyDown = moveX < -0.1F;
            in.rightKeyDown = moveX > 0.1F;
        }
    }

    // ---------------------------------------------------------------- меню (java.awt.Robot)

    private static Robot robot() {
        if (robot == null && !robotFailed) {
            try {
                if (GraphicsEnvironment.isHeadless()) throw new java.awt.HeadlessException();
                robot = new Robot();
                robot.setAutoDelay(0);
            } catch (Throwable t) {
                robotFailed = true;
                LOG.error("java.awt.Robot недоступен — управление меню геймпадом отключено", t);
            }
        }
        return robot;
    }

    private static void handleScreen(Minecraft mc, float lx, float ly, float ry, float dt,
                                     boolean[] down, boolean[] edge) {
        releaseGameKeys(mc);
        moveX = moveY = 0;
        jump = sneak = false;

        Robot r = robot();
        if (r == null) return;

        // курсор
        accX += lx * cursorSpeed * dt;
        accY += ly * cursorSpeed * dt;
        int dx = (int) accX;
        int dy = (int) accY;
        accX -= dx;
        accY -= dy;
        if (dx != 0 || dy != 0) {
            PointerInfo pi = MouseInfo.getPointerInfo();
            if (pi != null) {
                Point loc = pi.getLocation();
                r.mouseMove(loc.x + dx, loc.y + dy);
            }
        }

        // кнопки мыши: A = ЛКМ, X = ПКМ (LB+A = шифт-клик)
        if (heldMask == 0) {
            if (edge[A]) {
                if (down[LB]) {
                    r.keyPress(KeyEvent.VK_SHIFT);
                    shiftHeld = true;
                }
                heldMask = InputEvent.BUTTON1_DOWN_MASK;
                r.mousePress(heldMask);
            } else if (edge[X]) {
                heldMask = InputEvent.BUTTON3_DOWN_MASK;
                r.mousePress(heldMask);
            }
        } else {
            boolean stillDown = heldMask == InputEvent.BUTTON1_DOWN_MASK ? down[A] : down[X];
            if (!stillDown) releaseRobot();
        }

        // прокрутка правым стиком
        if (ry != 0) {
            scrollAcc += ry * 10 * dt;
            while (Math.abs(scrollAcc) >= 1) {
                int step = scrollAcc > 0 ? 1 : -1; // + = вниз
                r.mouseWheel(step);
                scrollAcc -= step;
            }
        } else {
            scrollAcc = 0;
        }

        // закрыть / назад = Esc
        if (edge[B] || edge[START] || (edge[Y] && mc.currentScreen instanceof GuiContainer)) {
            r.keyPress(KeyEvent.VK_ESCAPE);
            r.keyRelease(KeyEvent.VK_ESCAPE);
        }
    }

    private static void releaseRobot() {
        if (robot == null) return;
        if (heldMask != 0) {
            robot.mouseRelease(heldMask);
            heldMask = 0;
        }
        if (shiftHeld) {
            robot.keyRelease(KeyEvent.VK_SHIFT);
            shiftHeld = false;
        }
    }

    // ---------------------------------------------------------------- утилиты

    /** Нажать/отпустить клавишу-удержание (атака, использование). */
    private static void press(KeyBinding k, boolean isDown) {
        int code = k.getKeyCode();
        if (code == 0) return;
        if (isDown) KeyBinding.onTick(code);
        KeyBinding.setKeyBindState(code, isDown);
    }

    private static void setDown(KeyBinding k, boolean isDown) {
        int code = k.getKeyCode();
        if (code != 0) KeyBinding.setKeyBindState(code, isDown);
    }

    /** Одиночное нажатие (инвентарь, дроп и т.д.). */
    private static void tap(KeyBinding k) {
        int code = k.getKeyCode();
        if (code != 0) KeyBinding.onTick(code);
    }

    private static void releaseGameKeys(Minecraft mc) {
        if (prevRT) { press(mc.gameSettings.keyBindAttack, false); prevRT = false; }
        if (prevLT) { press(mc.gameSettings.keyBindUseItem, false); prevLT = false; }
        if (sprintDown) { setDown(mc.gameSettings.keyBindSprint, false); sprintDown = false; }
        sprintOn = false;
    }

    private static void neutral(Minecraft mc) {
        moveX = moveY = 0;
        jump = sneak = false;
        java.util.Arrays.fill(PREV, false);
        releaseGameKeys(mc);
        releaseRobot();
    }
}
