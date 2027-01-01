/*
 * Decompiled with CFR 0.152.
 * 
 * Could not load the following classes:
 *  com.nilo.plaf.nimrod.NimRODLookAndFeel
 *  com.nilo.plaf.nimrod.NimRODTheme
 */
package com.group_finity.mascot;

import com.group_finity.mascot.Manager;
import com.group_finity.mascot.Mascot;
import com.group_finity.mascot.NativeFactory;
import com.group_finity.mascot.Platform;
import com.group_finity.mascot.SettingsWindow;
import com.group_finity.mascot.config.Configuration;
import com.group_finity.mascot.config.Entry;
import com.group_finity.mascot.exception.BehaviorInstantiationException;
import com.group_finity.mascot.exception.CantBeAliveException;
import com.group_finity.mascot.image.ImagePairs;
import com.group_finity.mascot.imagesetchooser.ImageSetChooser;
import com.group_finity.mascot.sound.Sounds;
import com.joconner.i18n.Utf8ResourceBundleControl;
import com.nilo.plaf.nimrod.NimRODLookAndFeel;
import com.nilo.plaf.nimrod.NimRODTheme;
import java.awt.AWTException;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Properties;
import java.util.ResourceBundle;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.LogManager;
import java.util.logging.Logger;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JSeparator;
import javax.swing.LookAndFeel;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.plaf.metal.MetalTheme;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;

public class Main {
    private static final Logger log = Logger.getLogger(Main.class.getName());
    static final String BEHAVIOR_GATHER = "ChaseMouse";
    private final Manager manager = new Manager();
    private ArrayList<String> imageSets = new ArrayList();
    private ConcurrentHashMap<String, Configuration> configurations = new ConcurrentHashMap();
    private ConcurrentHashMap<String, ArrayList<String>> childImageSets = new ConcurrentHashMap();
    private static Main instance;
    private Properties properties = new Properties();
    private Platform platform;
    private ResourceBundle languageBundle;
    private JDialog form;
    private static JFrame frame;

    public static Main getInstance() {
        return instance;
    }

    public static void showError(String message) {
        JOptionPane.showMessageDialog(frame, message, "Error", 0);
    }

    public static void main(String[] args) {
        try {
            NeuroExtras.forceChooser = java.util.Arrays.asList(args).contains("--choose");
            Main.getInstance().run();
        }
        catch (OutOfMemoryError err) {
            log.log(Level.SEVERE, "Out of Memory Exception.  There are probably have too many Shimeji mascots in the image folder for your computer to handle.  Select fewer image sets or move some to the img/unused folder and try again.", err);
            Main.showError("Out of Memory.  There are probably have too many \nShimeji mascots for your computer to handle.\nSelect fewer image sets or move some to the \nimg/unused folder and try again.");
            System.exit(0);
        }
    }

    public void run() {
        com.group_finity.mascot.wayland.WaylandDesktop.start()
                .whenComplete((result, error) -> {
                    if (error != null) {
                        log.log(Level.WARNING, "Wayland renderer failed to start", error);
                    }
                });
        this.platform = System.getProperty("sun.arch.data.model").equals("64") ? Platform.x86_64 : Platform.x86;
        this.properties = new Properties();
        File settingsFile = new File("./conf/settings.properties");
        if (settingsFile.isFile()) {
            try (FileInputStream input = new FileInputStream(settingsFile);){
                this.properties.load(input);
            }
            catch (IOException e) {
                log.log(Level.SEVERE, "Failed to load settings", e);
            }
        }
        try {
            try {
                this.properties.setProperty("Language", com.group_finity.mascot.neuro.Lang.engine());
            } catch (Throwable neuroErr) { }
            this.languageBundle = this.loadLanguage(this.properties.getProperty("Language", "en-GB"));
        }
        catch (Exception ex) {
            log.log(Level.SEVERE, "Failed to load default language file", ex);
            Main.showError("The default language file could not be loaded. Ensure that you have the latest shimeji language.properties in your conf directory.");
            this.exit();
        }
        try {
            NimRODLookAndFeel lookAndFeel = new NimRODLookAndFeel();
            NimRODTheme theme = null;
            try {
                if (new File("./conf/theme.properties").isFile()) {
                    theme = new NimRODTheme("./conf/theme.properties");
                }
            }
            catch (Exception exc) {
                log.log(Level.SEVERE, "Failed to load theme properties", exc);
            }
            if (theme == null) {
                theme = new NimRODTheme();
                theme.setPrimary1(Color.decode("#1EA6EB"));
                theme.setPrimary2(Color.decode("#28B0F5"));
                theme.setPrimary3(Color.decode("#32BAFF"));
                theme.setSecondary1(Color.decode("#BCBCBE"));
                theme.setSecondary2(Color.decode("#C6C6C8"));
                theme.setSecondary3(Color.decode("#D0D0D2"));
                theme.setMenuOpacity(255);
                theme.setFrameOpacity(255);
            }
            if (!this.properties.containsKey("MenuDPI")) {
                this.properties.setProperty("MenuDPI", Math.max(Toolkit.getDefaultToolkit().getScreenResolution(), 96) + "");
                this.updateConfigFile();
            }
            float menuScaling = Float.parseFloat(this.properties.getProperty("MenuDPI", "96")) / 96.0f;
            Font font = theme.getUserTextFont().deriveFont((float)theme.getUserTextFont().getSize() * menuScaling);
            theme.setFont(font);
            NimRODLookAndFeel.setCurrentTheme((MetalTheme)theme);
            JFrame.setDefaultLookAndFeelDecorated(true);
            JDialog.setDefaultLookAndFeelDecorated(true);
            lookAndFeel.initialize();
            UIManager.setLookAndFeel((LookAndFeel)lookAndFeel);
        }
        catch (Exception ex) {
            try {
                UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
            }
            catch (Exception ex1) {
                log.log(Level.SEVERE, "Look & Feel unsupported.", ex1);
                this.exit();
            }
        }
        NeuroExtras.reload();
        NeuroExtras.loadStartupAnchors();
        if (!Boolean.parseBoolean(this.properties.getProperty("AlwaysShowShimejiChooser", "false")) && !NeuroExtras.forceChooser) {
            for (String set : this.properties.getProperty("ActiveShimeji", "").split("/")) {
                if (set.trim().isEmpty()) continue;
                if (NeuroExtras.isFormSet(set.trim()) || !NeuroExtras.isUsableSet(set.trim())) continue;
                this.imageSets.add(set.trim());
            }
        }
        if (this.imageSets.isEmpty()) {
            this.imageSets = new ImageSetChooser((Frame)frame, true).display();
            if (this.imageSets == null) {
                this.exit();
            }
            if (this.imageSets != null) {
                this.imageSets.removeIf(s0 -> NeuroExtras.isFormSet(s0) || !NeuroExtras.isUsableSet(s0));
            }
        }
        for (int index = 0; index < this.imageSets.size(); ++index) {
            if (this.loadConfiguration(this.imageSets.get(index))) continue;
            this.configurations.remove(this.imageSets.get(index));
            this.imageSets.remove(this.imageSets.get(index));
            --index;
        }
        if (this.imageSets.isEmpty()) {
            this.exit();
        }
        this.loadFormSets();
        this.createTrayIcon();
        for (String imageSet : this.imageSets) {
            this.createMascot(imageSet);
        }
        NeuroExtras.startupFinished(this.getManager());
        this.getManager().start();
        com.group_finity.mascot.neuro.Brain.start();
    }

    /** Neuro Combined: load form sets (e.g. Weuron, Neuron's witch form) without spawning them, so Transform can use them. */
    void loadFormSets() {
        for (String f : NeuroExtras.FORM_SETS) {
            try {
                if (this.imageSets.contains(f) || this.configurations.containsKey(f) || !NeuroExtras.isUsableSet(f)) continue;
                if (this.loadConfiguration(f)) {
                    log.log(Level.INFO, "NeuroForms: loaded form set {0} (not spawned)", f);
                } else {
                    this.configurations.remove(f);
                }
            } catch (Exception e) {
                log.log(Level.WARNING, "Failed to load form set " + f, e);
            }
        }
    }

    private boolean loadConfiguration(String imageSet) {
        try {
            String filePath = "./conf/";
            String actionsFile = filePath + "actions.xml";
            if (new File(filePath + "\u52d5\u4f5c.xml").exists()) {
                actionsFile = filePath + "\u52d5\u4f5c.xml";
            }
            if (new File((filePath = "./conf/" + imageSet + "/") + "actions.xml").exists()) {
                actionsFile = filePath + "actions.xml";
            } else if (new File(filePath + "\u52d5\u4f5c.xml").exists()) {
                actionsFile = filePath + "\u52d5\u4f5c.xml";
            } else if (new File(filePath + "\u00d5\u00ef\u00f2\u00f5\u00a2\u00a3.xml").exists()) {
                actionsFile = filePath + "\u00d5\u00ef\u00f2\u00f5\u00a2\u00a3.xml";
            } else if (new File(filePath + "\u00a6-\u00ba@.xml").exists()) {
                actionsFile = filePath + "\u00a6-\u00ba@.xml";
            } else if (new File(filePath + "\u00f4\u00ab\u00ec\u00fd.xml").exists()) {
                actionsFile = filePath + "\u00f4\u00ab\u00ec\u00fd.xml";
            } else if (new File(filePath + "one.xml").exists()) {
                actionsFile = filePath + "one.xml";
            } else if (new File(filePath + "1.xml").exists()) {
                actionsFile = filePath + "1.xml";
            }
            filePath = "./img/" + imageSet + "/conf/";
            if (new File(filePath + "actions.xml").exists()) {
                actionsFile = filePath + "actions.xml";
            } else if (new File(filePath + "\u52d5\u4f5c.xml").exists()) {
                actionsFile = filePath + "\u52d5\u4f5c.xml";
            } else if (new File(filePath + "\u00d5\u00ef\u00f2\u00f5\u00a2\u00a3.xml").exists()) {
                actionsFile = filePath + "\u00d5\u00ef\u00f2\u00f5\u00a2\u00a3.xml";
            } else if (new File(filePath + "\u00a6-\u00ba@.xml").exists()) {
                actionsFile = filePath + "\u00a6-\u00ba@.xml";
            } else if (new File(filePath + "\u00f4\u00ab\u00ec\u00fd.xml").exists()) {
                actionsFile = filePath + "\u00f4\u00ab\u00ec\u00fd.xml";
            } else if (new File(filePath + "one.xml").exists()) {
                actionsFile = filePath + "one.xml";
            } else if (new File(filePath + "1.xml").exists()) {
                actionsFile = filePath + "1.xml";
            }
            log.log(Level.INFO, imageSet + " Read Action File ({0})", actionsFile);
            Document actions = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(Files.newInputStream(Paths.get(actionsFile, new String[0]), new OpenOption[0]));
            Configuration configuration = new Configuration();
            configuration.load(new Entry(actions.getDocumentElement()), imageSet);
            filePath = "./conf/";
            String behaviorsFile = filePath + "behaviors.xml";
            if (new File(filePath + "\u884c\u52d5.xml").exists()) {
                behaviorsFile = filePath + "\u884c\u52d5.xml";
            }
            if (new File((filePath = "./conf/" + imageSet + "/") + "behaviors.xml").exists()) {
                behaviorsFile = filePath + "behaviors.xml";
            } else if (new File(filePath + "behavior.xml").exists()) {
                behaviorsFile = filePath + "behavior.xml";
            } else if (new File(filePath + "\u884c\u52d5.xml").exists()) {
                behaviorsFile = filePath + "\u884c\u52d5.xml";
            } else if (new File(filePath + "\u00de\u00ed\u00ee\u00d5\u00ef\u00f2.xml").exists()) {
                behaviorsFile = filePath + "\u00de\u00ed\u00ee\u00d5\u00ef\u00f2.xml";
            } else if (new File(filePath + "\u00aa\u00b5\u00a6-.xml").exists()) {
                behaviorsFile = filePath + "\u00aa\u00b5\u00a6-.xml";
            } else if (new File(filePath + "\u00ecs\u00f4\u00ab.xml").exists()) {
                behaviorsFile = filePath + "\u00ecs\u00f4\u00ab.xml";
            } else if (new File(filePath + "two.xml").exists()) {
                behaviorsFile = filePath + "two.xml";
            } else if (new File(filePath + "2.xml").exists()) {
                behaviorsFile = filePath + "2.xml";
            }
            filePath = "./img/" + imageSet + "/conf/";
            if (new File(filePath + "behaviors.xml").exists()) {
                behaviorsFile = filePath + "behaviors.xml";
            } else if (new File(filePath + "behavior.xml").exists()) {
                behaviorsFile = filePath + "behavior.xml";
            } else if (new File(filePath + "\u884c\u52d5.xml").exists()) {
                behaviorsFile = filePath + "\u884c\u52d5.xml";
            } else if (new File(filePath + "\u00de\u00ed\u00ee\u00d5\u00ef\u00f2.xml").exists()) {
                behaviorsFile = filePath + "\u00de\u00ed\u00ee\u00d5\u00ef\u00f2.xml";
            } else if (new File(filePath + "\u00aa\u00b5\u00a6-.xml").exists()) {
                behaviorsFile = filePath + "\u00aa\u00b5\u00a6-.xml";
            } else if (new File(filePath + "\u00ecs\u00f4\u00ab.xml").exists()) {
                behaviorsFile = filePath + "\u00ecs\u00f4\u00ab.xml";
            } else if (new File(filePath + "two.xml").exists()) {
                behaviorsFile = filePath + "two.xml";
            } else if (new File(filePath + "2.xml").exists()) {
                behaviorsFile = filePath + "2.xml";
            }
            log.log(Level.INFO, imageSet + " Read Behavior File ({0})", behaviorsFile);
            Document behaviors = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(Files.newInputStream(Paths.get(behaviorsFile, new String[0]), new OpenOption[0]));
            configuration.load(new Entry(behaviors.getDocumentElement()), imageSet);
            configuration.validate();
            this.configurations.put(imageSet, configuration);
            ArrayList<String> childMascots = new ArrayList<String>();
            for (Entry list : new Entry(actions.getDocumentElement()).selectChildren("ActionList")) {
                for (Entry node : list.selectChildren("Action")) {
                    String set;
                    if (node.getAttributes().containsKey("BornMascot")) {
                        set = node.getAttribute("BornMascot");
                        if (!childMascots.contains(set)) {
                            childMascots.add(set);
                        }
                        if (!this.configurations.containsKey(set) && NeuroExtras.isUsableSet(set)) {
                            this.loadConfiguration(set);
                        }
                    }
                    if (!node.getAttributes().containsKey("TransformMascot")) continue;
                    set = node.getAttribute("TransformMascot");
                    if (!childMascots.contains(set)) {
                        childMascots.add(set);
                    }
                    if (this.configurations.containsKey(set) || !NeuroExtras.isUsableSet(set)) continue;
                    this.loadConfiguration(set);
                }
            }
            this.childImageSets.put(imageSet, childMascots);
            return true;
        }
        catch (Exception e) {
            log.log(Level.SEVERE, "Failed to load configuration files", e);
            String lost = NeuroExtras.filesLost(imageSet);                                      // Neuro v3: said once, and what to do about it
            if (lost != null) { if (!lost.isEmpty()) Main.showError(lost); return false; }
            Main.showError(this.languageBundle.getString("FailedLoadConfigErrorMessage") + "\n" + e.getMessage() + "\n" + this.languageBundle.getString("SeeLogForDetails"));
            return false;
        }
    }

    private void createTrayIcon() {
        log.log(Level.INFO, "create a tray icon");
        if (com.sun.jna.Platform.isLinux()) {
            javax.swing.SwingUtilities.invokeLater(() -> createLinuxControls());
            return;
        }
        BufferedImage image = null;
        try {
            image = ImageIO.read(new File("./img/icon.png"));
        }
        catch (Exception e) {
            log.log(Level.SEVERE, "Failed to create tray icon", e);
            Main.showError(this.languageBundle.getString("FailedDisplaySystemTrayErrorMessage") + "\n" + this.languageBundle.getString("SeeLogForDetails"));
        }
        finally {
            if (image == null) {
                image = new BufferedImage(16, 16, 1);
            }
        }
        try {
            final TrayIcon icon = new TrayIcon(image, this.languageBundle.getString("ShimejiEE"));
            icon.addMouseListener(new MouseListener(){

                @Override
                public void mouseClicked(MouseEvent e) {
                }

                @Override
                public void mousePressed(MouseEvent e) {
                }

                @Override
                public void mouseReleased(MouseEvent event) {
                    if (event.isPopupTrigger()) {
                        if (Main.this.form != null) {
                            Main.this.form.dispose();
                        }
                        Main.this.form = new JDialog((Frame)frame, false);
                        final JPanel panel = new JPanel();
                        panel.setBorder(new EmptyBorder(5, 5, 5, 5));
                        Main.this.form.add(panel);
                        JButton btnCallShimeji = new JButton(Main.this.languageBundle.getString("CallShimeji"));
                        btnCallShimeji.addActionListener(event17 -> {
                            Main.this.createMascot();
                            Main.this.form.dispose();
                        });
                        JButton btnFollowCursor = new JButton(Main.this.languageBundle.getString("FollowCursor"));
                        btnFollowCursor.addActionListener(event16 -> {
                            Main.this.getManager().setBehaviorAll(Main.BEHAVIOR_GATHER);
                            Main.this.form.dispose();
                        });
                        JButton btnReduceToOne = new JButton(Main.this.languageBundle.getString("ReduceToOne"));
                        btnReduceToOne.addActionListener(event15 -> {
                            Main.this.getManager().remainOne();
                            Main.this.form.dispose();
                        });
                        JButton btnRestoreWindows = new JButton(Main.this.languageBundle.getString("RestoreWindows"));
                        btnRestoreWindows.addActionListener(event14 -> {
                            com.group_finity.mascot.neuro.Reach.restore(NativeFactory.getInstance().getEnvironment());
                            Main.this.form.dispose();
                        });
                        final JButton btnAllowedBehaviours = new JButton(Main.this.languageBundle.getString("AllowedBehaviours"));
                        btnAllowedBehaviours.addMouseListener(new MouseListener(){

                            @Override
                            public void mouseClicked(MouseEvent e) {
                            }

                            @Override
                            public void mousePressed(MouseEvent e) {
                            }

                            @Override
                            public void mouseReleased(MouseEvent e) {
                                btnAllowedBehaviours.setEnabled(true);
                            }

                            @Override
                            public void mouseEntered(MouseEvent e) {
                            }

                            @Override
                            public void mouseExited(MouseEvent e) {
                            }
                        });
                        btnAllowedBehaviours.addActionListener(event13 -> {
                            JCheckBoxMenuItem breedingMenu = new JCheckBoxMenuItem(Main.this.languageBundle.getString("BreedingCloning"), Boolean.parseBoolean(Main.this.properties.getProperty("Breeding", "true")));
                            breedingMenu.addItemListener(e -> {
                                breedingMenu.setState(Main.this.toggleBooleanSetting("Breeding", true));
                                Main.this.updateConfigFile();
                                btnAllowedBehaviours.setEnabled(true);
                            });
                            JCheckBoxMenuItem transientMenu = new JCheckBoxMenuItem(Main.this.languageBundle.getString("BreedingTransient"), Boolean.parseBoolean(Main.this.properties.getProperty("Transients", "true")));
                            transientMenu.addItemListener(e -> {
                                transientMenu.setState(Main.this.toggleBooleanSetting("Transients", true));
                                Main.this.updateConfigFile();
                                btnAllowedBehaviours.setEnabled(true);
                            });
                            JCheckBoxMenuItem transformationMenu = new JCheckBoxMenuItem(Main.this.languageBundle.getString("Transformation"), Boolean.parseBoolean(Main.this.properties.getProperty("Transformation", "true")));
                            transformationMenu.addItemListener(e -> {
                                transformationMenu.setState(Main.this.toggleBooleanSetting("Transformation", true));
                                Main.this.updateConfigFile();
                                btnAllowedBehaviours.setEnabled(true);
                            });
                            JCheckBoxMenuItem throwingMenu = new JCheckBoxMenuItem(Main.this.languageBundle.getString("ThrowingWindows"), Boolean.parseBoolean(Main.this.properties.getProperty("Throwing", "true")));
                            throwingMenu.addItemListener(e -> {
                                throwingMenu.setState(Main.this.toggleBooleanSetting("Throwing", true));
                                Main.this.updateConfigFile();
                                btnAllowedBehaviours.setEnabled(true);
                            });
                            JCheckBoxMenuItem soundsMenu = new JCheckBoxMenuItem(Main.this.languageBundle.getString("SoundEffects"), Boolean.parseBoolean(Main.this.properties.getProperty("Sounds", "true")));
                            soundsMenu.addItemListener(e -> {
                                boolean result = Main.this.toggleBooleanSetting("Sounds", true);
                                soundsMenu.setState(result);
                                Sounds.setMuted(!result);
                                Main.this.updateConfigFile();
                                btnAllowedBehaviours.setEnabled(true);
                            });
                            JCheckBoxMenuItem multiscreenMenu = new JCheckBoxMenuItem(Main.this.languageBundle.getString("Multiscreen"), Boolean.parseBoolean(Main.this.properties.getProperty("Multiscreen", "true")));
                            multiscreenMenu.addItemListener(e -> {
                                multiscreenMenu.setState(Main.this.toggleBooleanSetting("Multiscreen", true));
                                Main.this.updateConfigFile();
                                btnAllowedBehaviours.setEnabled(true);
                            });
                            JPopupMenu behaviourPopup = new JPopupMenu();
                            behaviourPopup.add(breedingMenu);
                            try {
                                JCheckBoxMenuItem neuroTemp = new JCheckBoxMenuItem("暫時分身（會自己消失）", com.group_finity.mascot.neuro.NeuroCfg.on("TempClones"));
                                neuroTemp.addItemListener(e -> {
                                    com.group_finity.mascot.neuro.NeuroCfg.setAndStore("TempClones", Boolean.toString(neuroTemp.getState()));
                                    btnAllowedBehaviours.setEnabled(true);
                                });
                                behaviourPopup.add(neuroTemp);
                            } catch (Throwable neuroErr) { }
                            behaviourPopup.add(transientMenu);
                            behaviourPopup.add(transformationMenu);
                            behaviourPopup.add(throwingMenu);
                            behaviourPopup.add(soundsMenu);
                            behaviourPopup.add(multiscreenMenu);
                            behaviourPopup.addPopupMenuListener(new PopupMenuListener(){

                                @Override
                                public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                                }

                                @Override
                                public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {
                                    if (panel.getMousePosition() != null) {
                                        btnAllowedBehaviours.setEnabled(panel.getMousePosition().x <= btnAllowedBehaviours.getX() || panel.getMousePosition().x >= btnAllowedBehaviours.getX() + btnAllowedBehaviours.getWidth() || panel.getMousePosition().y <= btnAllowedBehaviours.getY() || panel.getMousePosition().y >= btnAllowedBehaviours.getY() + btnAllowedBehaviours.getHeight());
                                    } else {
                                        btnAllowedBehaviours.setEnabled(true);
                                    }
                                }

                                @Override
                                public void popupMenuCanceled(PopupMenuEvent e) {
                                }
                            });
                            try { com.group_finity.mascot.neuro.NeuroMenus.style(behaviourPopup); } catch (Throwable neuroErr) { }
                            behaviourPopup.show(btnAllowedBehaviours, btnAllowedBehaviours.getWidth(), 0);
                            btnAllowedBehaviours.requestFocusInWindow();
                        });
                        final JButton btnNeuroOptions = new JButton(NeuroExtras.t("NeuroOptions", "Neuro options"));
                        btnNeuroOptions.addActionListener(eventN -> {
                            JPopupMenu neuroPopup = NeuroExtras.buildMenu(() -> btnNeuroOptions.setEnabled(true));
                            try { com.group_finity.mascot.neuro.NeuroMenus.style(neuroPopup); } catch (Throwable neuroErr) { }
                            neuroPopup.show(btnNeuroOptions, btnNeuroOptions.getWidth(), 0);
                        });
                        JButton btnChooseShimeji = new JButton(Main.this.languageBundle.getString("ChooseShimeji"));
                        btnChooseShimeji.addActionListener(event12 -> {
                            Main.this.form.dispose();
                            Main.this.neuroChooseShimeji();
                        });
                        JButton btnSettings = new JButton(Main.this.languageBundle.getString("Settings"));
                        btnSettings.addActionListener(event1 -> {
                            Main.this.form.dispose();
                            try {
                                com.group_finity.mascot.neuro.NeuroUi.showSettings("桌寵基本");
                            } catch (Throwable neuroErr) {
                                Main.this.neuroLegacySettings();
                            }
                        });
                        final JButton btnLanguage = new JButton(Main.this.languageBundle.getString("Language"));
                        btnLanguage.addActionListener(e -> {
                            Main.this.form.dispose();
                            com.group_finity.mascot.neuro.NeuroUi.showSettings("語言");
                        });
                        JButton btnPauseAll = new JButton(Main.this.getManager().isPaused() ? Main.this.languageBundle.getString("ResumeAnimations") : Main.this.languageBundle.getString("PauseAnimations"));
                        btnPauseAll.addActionListener(e -> {
                            Main.this.form.dispose();
                            Main.this.getManager().togglePauseAll();
                        });
                        JButton btnDismissAll = new JButton(Main.this.languageBundle.getString("DismissAll"));
                        btnDismissAll.addActionListener(e -> Main.this.exit());
                        boolean neuroStyled = false;
                        try {
                            btnSettings.setText("設定…");
                            btnDismissAll.setText("全部關閉（結束桌寵）");
                            btnDismissAll.putClientProperty(com.group_finity.mascot.neuro.NeuroMenus.DANGER_KEY, Boolean.TRUE);
                            btnAllowedBehaviours.setText(btnAllowedBehaviours.getText() + "  ›");
                            btnNeuroOptions.setText(btnNeuroOptions.getText() + "  ›");
                            btnLanguage.setText(btnLanguage.getText() + "…");
                            Main.this.form.setUndecorated(true);
                            com.group_finity.mascot.neuro.NeuroMenus.styleTrayForm(Main.this.form, com.group_finity.mascot.neuro.UiArt.get("avatar_evil_wink"),
                                new javax.swing.JComponent[]{btnCallShimeji, btnFollowCursor, btnReduceToOne, btnRestoreWindows, null,
                                    btnSettings, btnAllowedBehaviours, btnNeuroOptions, btnChooseShimeji, btnLanguage, null, btnPauseAll, btnDismissAll});
                            neuroStyled = true;
                        } catch (Throwable neuroErr) {
                            log.log(Level.WARNING, "neuro tray style", neuroErr);
                        }
                        float scaling = Float.parseFloat(Main.this.properties.getProperty("MenuDPI", "96")) / 96.0f;
                        if (!neuroStyled) {
                        panel.setLayout(new GridBagLayout());
                        GridBagConstraints gridBag = new GridBagConstraints();
                        gridBag.fill = 2;
                        gridBag.gridx = 0;
                        gridBag.gridy = 0;
                        panel.add((Component)btnCallShimeji, gridBag);
                        gridBag.insets = new Insets((int)(5.0f * scaling), 0, 0, 0);
                        ++gridBag.gridy;
                        panel.add((Component)btnFollowCursor, gridBag);
                        ++gridBag.gridy;
                        panel.add((Component)btnReduceToOne, gridBag);
                        ++gridBag.gridy;
                        panel.add((Component)btnRestoreWindows, gridBag);
                        ++gridBag.gridy;
                        panel.add((Component)new JSeparator(), gridBag);
                        ++gridBag.gridy;
                        panel.add((Component)btnAllowedBehaviours, gridBag);
                        ++gridBag.gridy;
                        panel.add((Component)btnNeuroOptions, gridBag);
                        ++gridBag.gridy;
                        panel.add((Component)btnChooseShimeji, gridBag);
                        ++gridBag.gridy;
                        panel.add((Component)btnSettings, gridBag);
                        ++gridBag.gridy;
                        panel.add((Component)btnLanguage, gridBag);
                        ++gridBag.gridy;
                        panel.add((Component)new JSeparator(), gridBag);
                        ++gridBag.gridy;
                        panel.add((Component)btnPauseAll, gridBag);
                        ++gridBag.gridy;
                        panel.add((Component)btnDismissAll, gridBag);
                        Main.this.form.setIconImage(icon.getImage());
                        Main.this.form.setTitle(Main.this.languageBundle.getString("ShimejiEE"));
                        Main.this.form.setDefaultCloseOperation(2);
                        Main.this.form.setAlwaysOnTop(true);
                        FontMetrics metrics = btnCallShimeji.getFontMetrics(btnCallShimeji.getFont());
                        int width = metrics.stringWidth(btnCallShimeji.getText());
                        width = Math.max(metrics.stringWidth(btnFollowCursor.getText()), width);
                        width = Math.max(metrics.stringWidth(btnReduceToOne.getText()), width);
                        width = Math.max(metrics.stringWidth(btnRestoreWindows.getText()), width);
                        width = Math.max(metrics.stringWidth(btnAllowedBehaviours.getText()), width);
                        width = Math.max(metrics.stringWidth(btnChooseShimeji.getText()), width);
                        width = Math.max(metrics.stringWidth(btnNeuroOptions.getText()), width);
                        width = Math.max(metrics.stringWidth(btnSettings.getText()), width);
                        width = Math.max(metrics.stringWidth(btnLanguage.getText()), width);
                        width = Math.max(metrics.stringWidth(btnPauseAll.getText()), width);
                        width = Math.max(metrics.stringWidth(btnDismissAll.getText()), width);
                        panel.setPreferredSize(new Dimension(width + 64, (int)(24.0f * scaling) + (int)(75.0f * scaling) + 11 * metrics.getHeight() + 92));
                        }
                        Main.this.form.pack();
                        Main.this.form.setLocation(event.getPoint().x - Main.this.form.getWidth(), event.getPoint().y - Main.this.form.getHeight());
                        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
                        if ((double)Main.this.form.getX() < screen.getX()) {
                            Main.this.form.setLocation(event.getPoint().x, Main.this.form.getY());
                        }
                        if ((double)Main.this.form.getY() < screen.getY()) {
                            Main.this.form.setLocation(Main.this.form.getX(), event.getPoint().y);
                        }
                        Main.this.form.setVisible(true);
                        Main.this.form.setMinimumSize(Main.this.form.getSize());
                    } else if (event.getButton() == 1) {
                        Main.this.createMascot();
                    } else if (event.getButton() == 2 && event.getClickCount() == 2) {
                        if (Main.this.getManager().isExitOnLastRemoved()) {
                            Main.this.getManager().setExitOnLastRemoved(false);
                            Main.this.getManager().disposeAll();
                        } else {
                            for (String imageSet : Main.this.imageSets) {
                                Main.this.createMascot(imageSet);
                            }
                            Main.this.getManager().setExitOnLastRemoved(true);
                        }
                    }
                }

                @Override
                public void mouseEntered(MouseEvent e) {
                }

                @Override
                public void mouseExited(MouseEvent e) {
                }
            });
            SystemTray.getSystemTray().add(icon);
        }
        catch (AWTException | UnsupportedOperationException e) {
            if (com.sun.jna.Platform.isLinux()) {
                log.log(Level.INFO, "System tray unavailable; use the mascot context menu", e);
                return;
            }
            log.log(Level.SEVERE, "Failed to create tray icon", e);
            Main.showError(this.languageBundle.getString("FailedDisplaySystemTrayErrorMessage") + "\n" + this.languageBundle.getString("SeeLogForDetails"));
            this.exit();
        }
    }

    private JFrame linuxControls;

    private void showLinuxControls() {
        if (linuxControls == null) createLinuxControls();
        if (!linuxControls.isDisplayable()) {
            linuxControls.pack();
            linuxControls.setLocationRelativeTo(null);
        }
        linuxControls.setVisible(true);
        if (!com.group_finity.mascot.wayland.WaylandDesktop.enabled()) linuxControls.setExtendedState(JFrame.NORMAL);
        linuxControls.toFront();
    }

    private void createLinuxControls() {
        if (linuxControls != null) return;
        boolean nativeWayland = com.group_finity.mascot.wayland.WaylandDesktop.enabled();
        linuxControls = new JFrame("NeuroPet");
        linuxControls.setDefaultCloseOperation(nativeWayland ? JFrame.DISPOSE_ON_CLOSE : JFrame.DO_NOTHING_ON_CLOSE);
        if (!nativeWayland) {
            linuxControls.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override public void windowClosing(java.awt.event.WindowEvent e) {
                    linuxControls.setExtendedState(JFrame.ICONIFIED);
                }
            });
        }
        try {
            linuxControls.setIconImage(ImageIO.read(new File("./img/icon.png")));
        } catch (Exception ignored) { }
        JPanel controls = new JPanel(new java.awt.GridLayout(0, 1, 8, 8));
        controls.setBorder(new EmptyBorder(12, 12, 12, 12));
        JButton settings = new JButton(languageBundle.getString("Settings"));
        settings.addActionListener(e -> com.group_finity.mascot.neuro.NeuroUi.showSettings("桌寵基本"));
        JButton choose = new JButton(languageBundle.getString("ChooseShimeji"));
        choose.addActionListener(e -> neuroChooseShimeji());
        JButton summon = new JButton(languageBundle.getString("CallShimeji"));
        summon.addActionListener(e -> createMascot());
        JButton pause = new JButton(languageBundle.getString("PauseAnimations"));
        pause.addActionListener(e -> {
            getManager().togglePauseAll();
            pause.setText(languageBundle.getString(getManager().isPaused() ?
                    "ResumeAnimations" : "PauseAnimations"));
        });
        JButton exit = new JButton(languageBundle.getString("DismissAll"));
        exit.addActionListener(e -> exit());
        for (JButton b : new JButton[]{settings, choose, summon, pause, exit}) controls.add(b);
        linuxControls.setContentPane(controls);
        if (!nativeWayland) {
            linuxControls.pack();
            linuxControls.setLocationRelativeTo(null);
            linuxControls.setVisible(true);
            linuxControls.setExtendedState(JFrame.ICONIFIED);
        }
        if (com.group_finity.mascot.wayland.WaylandDesktop.registerGnomeControls(this::showLinuxControls)) return;
        com.group_finity.mascot.neuro.LinuxTray.start(command -> {
            switch (command) {
                case "OPEN": showLinuxControls(); break;
                case "SETTINGS": settings.doClick(); break;
                case "SUMMON": summon.doClick(); break;
                case "PAUSE": pause.doClick(); break;
                case "EXIT": exit.doClick(); break;
                default: break;
            }
        }, this::createLinuxAwtTray, settings.getText(), summon.getText(),
                "Pause / resume", exit.getText());
    }

    private void createLinuxAwtTray() {
        if (!SystemTray.isSupported()) {
            log.log(Level.INFO, com.group_finity.mascot.wayland.WaylandDesktop.enabled()
                    ? "System tray unavailable; use the pet context menu"
                    : "System tray unavailable; use the NeuroPet taskbar window");
            return;
        }
        try {
            java.awt.PopupMenu menu = new java.awt.PopupMenu();
            java.awt.MenuItem open = new java.awt.MenuItem("NeuroPet");
            open.addActionListener(e -> javax.swing.SwingUtilities.invokeLater(this::showLinuxControls));
            java.awt.MenuItem preferences = new java.awt.MenuItem(languageBundle.getString("Settings"));
            preferences.addActionListener(e -> javax.swing.SwingUtilities.invokeLater(
                    () -> com.group_finity.mascot.neuro.NeuroUi.showSettings("桌寵基本")));
            java.awt.MenuItem quit = new java.awt.MenuItem(languageBundle.getString("DismissAll"));
            quit.addActionListener(e -> javax.swing.SwingUtilities.invokeLater(this::exit));
            menu.add(open);
            menu.add(preferences);
            menu.addSeparator();
            menu.add(quit);
            java.awt.Image trayImage = linuxControls.getIconImage();
            if (trayImage == null) trayImage = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
            TrayIcon tray = new TrayIcon(trayImage, "NeuroPet", menu);
            tray.setImageAutoSize(true);
            tray.addActionListener(e -> javax.swing.SwingUtilities.invokeLater(this::showLinuxControls));
            SystemTray.getSystemTray().add(tray);
        } catch (AWTException | UnsupportedOperationException e) {
            log.log(Level.INFO, "Tray unavailable; use the NeuroPet taskbar window", e);
        }
    }

    // ---------------------------------------------------------------- hooks for the Neuro settings window

    public void neuroChooseShimeji() {
        ImageSetChooser chooser = new ImageSetChooser((Frame)frame, true);
        try { chooser.setIconImage(ImageIO.read(new File("./img/icon.png"))); } catch (Exception e) { }
        this.setActiveImageSets(chooser.display());
    }

    /** The original Shimeji-ee settings window (interactive windows list, environment, ...). */
    public void neuroLegacySettings() {
        SettingsWindow dialog = new SettingsWindow((Frame)frame, true);
        try { dialog.setIconImage(ImageIO.read(new File("./img/icon.png"))); } catch (Exception e) { }
        dialog.display();
        if (dialog.getEnvironmentReloadRequired() || dialog.getImageReloadRequired()) {
            this.neuroReloadMascots(dialog.getEnvironmentReloadRequired());
        }
        if (dialog.getInteractiveWindowReloadRequired()) {
            NativeFactory.getInstance().getEnvironment().refreshCache();
        }
    }

    /** Rebuilds every mascot (after scale / filter / environment changes). */
    public void neuroReloadMascots(boolean environment) {
        if (environment) {
            NativeFactory.getInstance().getEnvironment().dispose();
            NativeFactory.resetInstance();
        }
        boolean isExit = this.getManager().isExitOnLastRemoved();
        this.getManager().setExitOnLastRemoved(false);
        this.getManager().disposeAll();
        ImagePairs.clear();
        this.configurations.clear();
        for (String imageSet : this.imageSets) {
            this.loadConfiguration(imageSet);
        }
        this.loadFormSets();
        for (String imageSet : this.imageSets) {
            this.createMascot(imageSet);
        }
        this.getManager().setExitOnLastRemoved(isExit);
    }

    public void createMascot() {
        int length = this.imageSets.size();
        int random = (int)((double)length * Math.random());
        this.createMascot(this.imageSets.get(random));
    }

    public void createMascot(String imageSet) {
        log.log(Level.INFO, "create a mascot");
        Mascot mascot = new Mascot(imageSet);
        Point remembered = NeuroExtras.takeStartupAnchor(imageSet);
        mascot.setAnchor(remembered != null ? remembered : new Point(-4000, -4000));
        mascot.setLookRight(Math.random() < 0.5);
        try {
            mascot.setBehavior(this.getConfiguration(imageSet).buildBehavior(null, mascot));
            this.getManager().add(mascot);
        }
        catch (BehaviorInstantiationException e) {
            log.log(Level.SEVERE, "Failed to initialize the first action", e);
            Main.showError(this.languageBundle.getString("FailedInitialiseFirstActionErrorMessage") + "\n" + e.getMessage() + "\n" + this.languageBundle.getString("SeeLogForDetails"));
            mascot.dispose();
        }
        catch (CantBeAliveException e) {
            log.log(Level.SEVERE, "Fatal Error", e);
            Main.showError(this.languageBundle.getString("FailedInitialiseFirstActionErrorMessage") + "\n" + e.getMessage() + "\n" + this.languageBundle.getString("SeeLogForDetails"));
            mascot.dispose();
        }
        catch (Exception e) {
            log.log(Level.SEVERE, imageSet + " fatal error, can not be started.", e);
            Main.showError(this.languageBundle.getString("CouldNotCreateShimejiErrorMessage") + " " + imageSet + ".\n" + e.getMessage() + "\n" + this.languageBundle.getString("SeeLogForDetails"));
            mascot.dispose();
        }
    }

    /** Neuro Combined: the menus of the original program in another language (conf/language_*.properties). The mascots stay as they are. */
    public void neuroLanguage(String tag) {
        this.properties.setProperty("Language", tag);
        try {
            this.languageBundle = this.loadLanguage(tag);
        }
        catch (Exception ex) {
            log.log(Level.WARNING, "Failed to load the language " + tag, ex);
        }
        this.updateConfigFile();
    }

    private ResourceBundle loadLanguage(String tag) throws IOException {
        try (URLClassLoader loader = new URLClassLoader(new URL[]{new File("./conf").toURI().toURL()});){
            return ResourceBundle.getBundle("language", Locale.forLanguageTag(tag), loader, new Utf8ResourceBundleControl(false));
        }
    }

    private boolean toggleBooleanSetting(String propertyName, boolean defaultValue) {
        if (Boolean.parseBoolean(this.properties.getProperty(propertyName, defaultValue + ""))) {
            this.properties.setProperty(propertyName, "false");
            return false;
        }
        this.properties.setProperty(propertyName, "true");
        return true;
    }

    private void updateConfigFile() {
        try (FileOutputStream output = new FileOutputStream("./conf/settings.properties");){
            this.properties.store(output, "Shimeji-ee Configuration Options");
        }
        catch (Exception e) {
            e.printStackTrace();
        }
    }

    private void setActiveImageSets(ArrayList<String> newImageSets) {
        if (newImageSets == null) {
            return;
        }
        ArrayList<String> toRemove = new ArrayList<String>(this.imageSets);
        toRemove.removeAll(newImageSets);
        ArrayList<String> toAdd = new ArrayList<String>();
        ArrayList<String> toRetain = new ArrayList<String>();
        for (String set : newImageSets) {
            if (!this.imageSets.contains(set)) {
                toAdd.add(set);
            }
            if (!toRetain.contains(set)) {
                toRetain.add(set);
            }
            this.populateArrayListWithChildSets(set, toRetain);
        }
        boolean isExit = this.getManager().isExitOnLastRemoved();
        this.getManager().setExitOnLastRemoved(false);
        for (String r : toRemove) {
            this.removeLoadedImageSet(r, toRetain);
        }
        for (String a : toAdd) {
            this.addImageSet(a);
        }
        this.getManager().setExitOnLastRemoved(isExit);
    }

    private void populateArrayListWithChildSets(String imageSet, ArrayList<String> childList) {
        if (this.childImageSets.containsKey(imageSet)) {
            for (String set : this.childImageSets.get(imageSet)) {
                if (childList.contains(set)) continue;
                this.populateArrayListWithChildSets(set, childList);
                childList.add(set);
            }
        }
    }

    private void removeLoadedImageSet(String imageSet, ArrayList<String> setsToIgnore) {
        if (this.childImageSets.containsKey(imageSet)) {
            for (String set : this.childImageSets.get(imageSet)) {
                if (setsToIgnore.contains(set)) continue;
                setsToIgnore.add(set);
                this.imageSets.remove(imageSet);
                this.getManager().remainNone(imageSet);
                this.configurations.remove(imageSet);
                ImagePairs.removeAll(imageSet);
                this.removeLoadedImageSet(set, setsToIgnore);
            }
        }
        if (!setsToIgnore.contains(imageSet)) {
            this.imageSets.remove(imageSet);
            this.getManager().remainNone(imageSet);
            this.configurations.remove(imageSet);
            ImagePairs.removeAll(imageSet);
        }
    }

    private void addImageSet(String imageSet) {
        if (this.configurations.containsKey(imageSet)) {
            this.imageSets.add(imageSet);
            this.createMascot(imageSet);
        } else if (this.loadConfiguration(imageSet)) {
            this.imageSets.add(imageSet);
            this.createMascot(imageSet);
        } else {
            this.configurations.remove(imageSet);
        }
    }

    public Configuration getConfiguration(String imageSet) {
        return this.configurations.get(imageSet);
    }

    private Manager getManager() {
        return this.manager;
    }

    public Platform getPlatform() {
        return this.platform;
    }

    public Properties getProperties() {
        return this.properties;
    }

    public ResourceBundle getLanguageBundle() {
        return this.languageBundle;
    }

    public void exit() {
        NeuroExtras.savePositions(this.getManager());
        com.group_finity.mascot.neuro.Brain.shutdown();
        com.group_finity.mascot.wayland.WaylandDesktop.shutdown();
        this.getManager().disposeAll();
        this.getManager().stop();
        System.exit(0);
    }

    static {
        try (FileInputStream input = new FileInputStream("./conf/logging.properties");){
            LogManager.getLogManager().readConfiguration(input);
        }
        catch (IOException | SecurityException e) {
            e.printStackTrace();
        }
        catch (OutOfMemoryError err) {
            log.log(Level.SEVERE, "Out of Memory Exception.  There are probably have too many Shimeji mascots in the image folder for your computer to handle.  Select fewer image sets or move some to the img/unused folder and try again.", err);
            Main.showError("Out of Memory.  There are probably have too many \nShimeji mascots for your computer to handle.\nSelect fewer image sets or move some to the \nimg/unused folder and try again.");
            System.exit(0);
        }
        instance = new Main();
        frame = new JFrame();
    }
}

