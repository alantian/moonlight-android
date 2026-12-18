package com.limelight.utils;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import com.limelight.AppView;
import com.limelight.LimeLog;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.NvHTTP;

import org.xmlpull.v1.XmlPullParserException;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Writes one game entry file per host app into a frontend's ROMs folder and, when given the
 * ES-DE folder, registers our system there and copies cached cover art.
 *
 * Both folders come from the Storage Access Framework, so no storage permission is needed.
 * Ported from RamazanKara/nightjar@1a9f6ac11 (FrontendExporter).
 */
public final class FrontendExporter {
    private static final String ENTRY_MIME = "application/octet-stream";

    public static final class Result {
        public int written;
        public int removed;
    }

    private final Context context;
    private final ContentResolver resolver;
    private final String hostUuid;
    private final String hostName;

    public FrontendExporter(Context context, String hostUuid, String hostName) {
        this.context = context.getApplicationContext();
        this.resolver = context.getContentResolver();
        this.hostUuid = hostUuid;
        this.hostName = hostName;
    }

    /**
     * Apps from the cached host list, without the ones hidden in the app grid and without
     * Vibeshine's host-control tiles (Remote Monitor / Remote Input …), which are not games.
     */
    public List<NvApp> loadApps() {
        List<NvApp> apps = new ArrayList<>();
        try {
            String raw = CacheHelper.readInputStreamToString(
                    CacheHelper.openCacheFileForInput(context.getCacheDir(), "applist", hostUuid));
            if (raw.isEmpty()) {
                return apps;
            }
            Set<String> hidden = context.getSharedPreferences(AppView.HIDDEN_APPS_PREF_FILENAME, Context.MODE_PRIVATE)
                    .getStringSet(hostUuid, new HashSet<String>());
            for (NvApp app : NvHTTP.getAppListByReader(new StringReader(raw))) {
                if (!app.isHostControl() && !hidden.contains(Integer.toString(app.getAppId()))) {
                    apps.add(app);
                }
            }
        } catch (IOException | XmlPullParserException e) {
            LimeLog.info("No cached app list for frontend export: " + e.getMessage());
        }
        return apps;
    }

    /**
     * Writes or updates one entry per app and removes entries an earlier export wrote for this
     * host whose app is gone or hidden now. {@code esdeTree} may be null (other frontends).
     */
    public Result export(List<NvApp> apps, Uri romsTree, Uri esdeTree) throws IOException {
        Result result = new Result();
        Uri systemDir = directory(romsTree, treeRoot(romsTree), FrontendEntry.ES_SYSTEM_NAME);

        Map<String, Uri> existingUris = new HashMap<>();
        Map<String, Map<String, String>> existingEntries = new HashMap<>();
        for (Map.Entry<String, Uri> child : listChildren(romsTree, systemDir).entrySet()) {
            String key = child.getKey().toLowerCase(Locale.ROOT);
            existingUris.put(key, child.getValue());
            existingEntries.put(key, key.endsWith(FrontendEntry.EXTENSION) ? readEntry(child.getValue()) : null);
        }

        Uri coversDir = null;
        Set<String> existingCovers = new HashSet<>();
        if (esdeTree != null) {
            registerEsDeSystem(esdeTree);
            Uri media = directory(esdeTree, treeRoot(esdeTree), "downloaded_media");
            Uri systemMedia = directory(esdeTree, media, FrontendEntry.ES_SYSTEM_NAME);
            coversDir = directory(esdeTree, systemMedia, "covers");
            for (String name : listChildren(esdeTree, coversDir).keySet()) {
                existingCovers.add(name.toLowerCase(Locale.ROOT));
            }
        }

        Set<String> used = new HashSet<>();
        for (NvApp app : apps) {
            String base = FrontendEntry.chooseBaseName(app.getAppName(), hostName, hostUuid,
                    used, existingEntries);
            String fileName = base + FrontendEntry.EXTENSION;
            String key = fileName.toLowerCase(Locale.ROOT);
            used.add(key);

            Uri entry = existingUris.get(key);
            if (entry == null) {
                entry = create(systemDir, ENTRY_MIME, fileName);
            }
            writeText(entry, FrontendEntry.serialize(hostUuid, hostName,
                    app.getUuid(), app.getAppName(), app.getAppId()));
            result.written++;

            String cover = (base + ".png").toLowerCase(Locale.ROOT);
            if (coversDir != null && !existingCovers.contains(cover)) {
                copyCover(app, coversDir, base + ".png");
                existingCovers.add(cover);
            }
        }

        // Entries an earlier export wrote for this host that no app claimed this time
        for (Map.Entry<String, Map<String, String>> old : existingEntries.entrySet()) {
            if (!used.contains(old.getKey()) && old.getValue() != null &&
                    FrontendEntry.exportedFor(old.getValue(), hostUuid)) {
                try {
                    if (DocumentsContract.deleteDocument(resolver, existingUris.get(old.getKey()))) {
                        result.removed++;
                    }
                } catch (IOException | RuntimeException e) {
                    LimeLog.warning("Unable to remove stale frontend entry " + old.getKey() + ": " + e.getMessage());
                }
            }
        }
        return result;
    }

    private Map<String, String> readEntry(Uri uri) {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) {
                return null;
            }
            return FrontendEntry.parse(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            // Not one of ours (or unreadable): never overwritten or removed
            return null;
        }
    }

    private void registerEsDeSystem(Uri esdeTree) throws IOException {
        Uri custom = directory(esdeTree, treeRoot(esdeTree), "custom_systems");
        Map<String, Uri> files = listChildren(esdeTree, custom);
        mergeXml(custom, files, "es_systems.xml", false);
        mergeXml(custom, files, "es_find_rules.xml", true);
    }

    private void mergeXml(Uri dir, Map<String, Uri> files, String name, boolean findRules) throws IOException {
        Uri file = files.get(name);
        String existing = null;
        if (file != null) {
            try (InputStream in = resolver.openInputStream(file)) {
                existing = in == null ? null : CacheHelper.readInputStreamToString(in);
            }
        }
        String merged;
        try {
            merged = findRules ? FrontendEntry.mergeEsFindRules(existing, context.getPackageName())
                    : FrontendEntry.mergeEsSystems(existing);
        } catch (IllegalArgumentException e) {
            // Never overwrite a file we can't parse; the user's other custom systems live there
            throw new IOException("Unable to update ES-DE " + name + ": " + e.getMessage(), e);
        }
        if (file == null) {
            file = create(dir, "text/xml", name);
        }
        writeText(file, merged);
    }

    private void copyCover(NvApp app, Uri coversDir, String name) {
        File cached = CacheHelper.openPath(false, context.getCacheDir(), "boxart",
                hostUuid, app.getAppId() + ".png");
        if (!cached.isFile()) {
            return;
        }
        try (InputStream in = new FileInputStream(cached);
             OutputStream out = resolver.openOutputStream(create(coversDir, "image/png", name), "wt")) {
            if (out == null) {
                return;
            }
            byte[] buffer = new byte[16384];
            int count;
            while ((count = in.read(buffer)) != -1) {
                out.write(buffer, 0, count);
            }
        } catch (IOException | RuntimeException e) {
            // Covers are a convenience; ES-DE's scraper can still fetch them
            LimeLog.warning("Unable to copy cover for " + app.getAppName() + ": " + e.getMessage());
        }
    }

    private void writeText(Uri file, String text) throws IOException {
        try (OutputStream out = resolver.openOutputStream(file, "wt")) {
            if (out == null) {
                throw new IOException("Unable to write " + file);
            }
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static Uri treeRoot(Uri tree) {
        return DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
    }

    private Uri directory(Uri tree, Uri parent, String name) throws IOException {
        Uri dir = listChildren(tree, parent).get(name);
        return dir != null ? dir : create(parent, Document.MIME_TYPE_DIR, name);
    }

    private Uri create(Uri parent, String mime, String name) throws IOException {
        Uri created = DocumentsContract.createDocument(resolver, parent, mime, name);
        if (created == null) {
            throw new IOException("Unable to create " + name);
        }
        return created;
    }

    private Map<String, Uri> listChildren(Uri tree, Uri parent) throws IOException {
        Map<String, Uri> children = new HashMap<>();
        Uri query = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent));
        try (Cursor cursor = resolver.query(query, new String[]{
                Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (cursor == null) {
                throw new IOException("Unable to list folder");
            }
            while (cursor.moveToNext()) {
                children.put(cursor.getString(1), DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)));
            }
        }
        return children;
    }
}
