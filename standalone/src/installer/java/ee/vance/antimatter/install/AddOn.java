package ee.vance.antimatter.install;

import javax.swing.JOptionPane;
import java.io.File;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/** Double-click Antimatter Shaders: opens the installer Antimatter left in the game folder and hands itself over. */
public final class AddOn {
    private AddOn() {
    }

    public static void main(String[] a) throws Exception {
        Properties about = new Properties();
        InputStream in = AddOn.class.getResourceAsStream("/antimatter-addons/antimatter_shaders.properties");
        about.load(in);
        in.close();
        File self = new File(AddOn.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        boolean window = a.length == 0;
        String inside = "antimatter/" + about.getProperty("minecraft") + "/antimatter.jar";
        File core = null;
        for (File home : a.length > 1 ? Collections.singletonList(new File(a[1])) : homes()) {
            File f = new File(home, inside);
            if (f.isFile() && (core == null || f.lastModified() > core.lastModified())) core = f;
        }
        String least = about.getProperty("antimatter"), has = core == null ? null : version(core);
        if (core == null || has != null && older(has, least)) {
            String text = core == null ? "Install Antimatter " + about.getProperty("minecraft") + " first, then open this file again."
                    : "Antimatter Shaders " + about.getProperty("version") + " needs Antimatter " + least + " or newer, and " + has + " is installed.\nInstall the newer Antimatter first, then open this file again.";
            if (window) JOptionPane.showMessageDialog(null, text, "Antimatter Shaders", JOptionPane.PLAIN_MESSAGE);
            else System.err.println(text);
            System.exit(1);
        }
        String[] args = new String[a.length + 2];
        args[0] = "--addon";
        args[1] = self.getPath();
        System.arraycopy(a, 0, args, 2, a.length);
        ClassLoader l = new URLClassLoader(new URL[]{core.toURI().toURL()}, ClassLoader.getSystemClassLoader().getParent());
        Thread.currentThread().setContextClassLoader(l);
        l.loadClass("ee.vance.antimatter.install.Installer").getMethod("main", String[].class).invoke(null, (Object) args);
    }

    /** What an installed Antimatter says about itself, null when it says nothing. */
    private static String version(File core) throws java.io.IOException {
        java.util.zip.ZipFile z = new java.util.zip.ZipFile(core);
        try {
            java.util.zip.ZipEntry e = z.getEntry("antimatter-install.properties");
            if (e == null) return null;
            Properties p = new Properties();
            InputStream in = z.getInputStream(e);
            p.load(in);
            in.close();
            return p.getProperty("version");
        } finally {
            z.close();
        }
    }

    /** 0.5.9 is older than 0.5.11. */
    static boolean older(String is, String least) {
        String[] a = is.split("[.+-]"), b = least.split("[.+-]");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = number(a, i), y = number(b, i);
            if (x != y) return x < y;
        }
        return false;
    }

    private static int number(String[] parts, int i) {
        try {
            return i < parts.length ? Integer.parseInt(parts[i]) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Every folder Antimatter's installer can have left itself in: game folders of Mojang's launcher, instances of the others. */
    private static List<File> homes() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT), home = System.getProperty("user.home");
        List<File> out = new ArrayList<File>(), launchers = new ArrayList<File>();
        File data;
        if (os.contains("win")) {
            data = new File(System.getenv("APPDATA") != null ? System.getenv("APPDATA") : home);
            out.add(new File(data, ".minecraft"));
            launchers.add(new File(home, "scoop/persist/prismlauncher"));
            launchers.add(new File(home, "scoop/persist/multimc"));
        } else if (os.contains("mac")) {
            data = new File(home, "Library/Application Support");
            out.add(new File(data, "minecraft"));
        } else {
            data = new File(System.getenv("XDG_DATA_HOME") != null ? System.getenv("XDG_DATA_HOME") : home + "/.local/share");
            out.add(new File(home, ".minecraft"));
            out.add(new File(home, ".var/app/com.mojang.Minecraft/.minecraft"));
            out.add(new File(home, "snap/mc-installer/current/.minecraft"));
            launchers.add(new File(home, ".var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher"));
        }
        for (String n : new String[]{"PrismLauncher", "PolyMC", "multimc"}) launchers.add(new File(data, n));
        for (File l : launchers) {
            File[] instances = new File(l, "instances").listFiles();
            if (instances != null) out.addAll(Arrays.asList(instances));
        }
        return out;
    }
}
