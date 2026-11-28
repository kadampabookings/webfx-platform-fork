package dev.webfx.platform.storage.spi.impl.jre;

import dev.webfx.platform.boot.spi.impl.ApplicationModuleBooterManager;
import dev.webfx.platform.console.Console;
import dev.webfx.platform.scheduler.Scheduled;
import dev.webfx.platform.scheduler.Scheduler;
import dev.webfx.platform.storage.spi.LocalStorageProvider;
import dev.webfx.platform.storagelocation.StorageLocation;
import dev.webfx.platform.visibility.Visibility;
import dev.webfx.platform.visibility.VisibilityState;

import java.io.*;
import java.nio.file.Paths;

/**
 * @author Bruno Salmon
 */
public final class JreLocalStorageProvider extends JreStorageProvider implements LocalStorageProvider {

    private final File locateStorageFile = Paths.get(StorageLocation.getInternalStorageLocation() , "localStorage.properties").toFile();
    private Scheduled saveScheduled;

    public JreLocalStorageProvider() {
        loadProperties();
        Visibility.addVisibilityListener(visibilityState -> {
            if (visibilityState == VisibilityState.HIDDEN)
                storeProperties();
        });
        // SAVED ON THE WAY OUT, which is the only chance a short-lived process gets. Changes are
        // otherwise written by Scheduler.runOnIdle, and a one-shot command-line program exits through
        // System.exit() without ever going idle — so nothing it stored, and nothing it REMOVED, ever
        // reached the file. That cuts both ways and the second way is the dangerous one: the read-scope
        // CLI clears this store at boot to get a stale session token off the disk, the clear succeeded in
        // memory, every later read agreed it was gone, and the file kept it. It had been reporting a
        // removal that never happened on every run for an afternoon.
        //
        // System.exit() runs shutdown hooks, so this is the hook's natural job. For the applications that
        // DO go idle it changes nothing: storeProperties() is guarded by hasUnsavedChanges.
        Runtime.getRuntime().addShutdownHook(new Thread(this::storeProperties));
    }

    private void loadProperties() {
        try (InputStream is = new FileInputStream(locateStorageFile)) {
            properties.load(is);
        } catch (FileNotFoundException ignored) {
        } catch (Exception e) {
            Console.log("Exception while loading local storage file: " + e.getMessage());
        }
    }

    private void storeProperties() {
        if (hasUnsavedChanges) {
            try {
                locateStorageFile.getParentFile().mkdirs();
                locateStorageFile.createNewFile();
            } catch (IOException e) {
                Console.log("Exception while creating local storage file: " + e.getMessage());
            }
            try (OutputStream os = new FileOutputStream(locateStorageFile)) {
                // Progress, not an event: a successful save is the normal case, and it happens whenever
                // anything is stored. In a one-shot command-line program it arrived mid-sentence, between a
                // prompt and the answer being typed into it - the worst possible place for a line that says
                // nothing. The two Console.log calls either side of it stay unconditional: a storage file that
                // could not be created or written IS worth saying, whatever kind of executable this is.
                if (ApplicationModuleBooterManager.isProgressLogging())
                    Console.log("Saving local storage file");
                properties.store(os, null);
                markAsSaved();
            } catch (Exception e) {
                Console.log("Exception while saving local storage file: " + e.getMessage());
            }
        }
    }

    @Override
    protected void markAsChanged() {
        super.markAsChanged();
        if (saveScheduled == null) {
            saveScheduled = Scheduler.runOnIdle(this::storeProperties);
        }
    }

    @Override
    protected void markAsSaved() {
        super.markAsSaved();
        if (saveScheduled != null) {
            saveScheduled.cancel();
            saveScheduled = null;
        }
    }
}
