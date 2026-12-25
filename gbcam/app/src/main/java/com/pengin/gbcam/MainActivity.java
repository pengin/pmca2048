package com.pengin.gbcam;

import android.content.Intent;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;

/** ROM picker: lists the bundled ROM (if any) and .gb/.gbc files on the SD card. Also shows storage diagnostics. */
public class MainActivity extends BaseActivity implements AdapterView.OnItemClickListener {

    private ListView listView;
    private TextView emptyView;
    private TextView debugView;
    private ArrayList<File> romFiles = new ArrayList<File>();
    private boolean hasBundledRom = false; // listed first when present

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        listView = (ListView) findViewById(R.id.listView);
        emptyView = (TextView) findViewById(R.id.emptyView);
        debugView = (TextView) findViewById(R.id.debugView);
        listView.setOnItemClickListener(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateList();
    }

    private void updateList() {
        romFiles.clear();
        ArrayList<String> names = new ArrayList<String>();

        hasBundledRom = isRomBundled();
        if (hasBundledRom)
            names.add(getString(R.string.bundled_rom));

        File ext = Environment.getExternalStorageDirectory();
        collect(ext, names, 3, new int[] { 0 });

        if (!Native.loaded) {
            emptyView.setText("Native library libgbcam.so を読み込めませんでした:\n" + Native.loadError);
            emptyView.setVisibility(View.VISIBLE);
        } else if (names.isEmpty()) {
            emptyView.setText(R.string.rom_help);
            emptyView.setVisibility(View.VISIBLE);
        } else {
            emptyView.setVisibility(View.GONE);
        }

        listView.setAdapter(new ArrayAdapter<String>(this, R.layout.rom_list_item, names));
        debugView.setText(buildDebugText(ext));
    }

    /** True if build-gbcam.sh put a ROM into the APK (GBCAM_ROM). */
    private boolean isRomBundled() {
        try {
            getAssets().open(EmuActivity.BUNDLED_ROM_ASSET).close();
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    private String buildDebugText(File ext) {
        StringBuilder sb = new StringBuilder();
        sb.append("ext=").append(ext.getAbsolutePath()).append('\n');
        sb.append("state=").append(Environment.getExternalStorageState()).append('\n');
        sb.append("filesDir=").append(getFilesDir().getAbsolutePath()).append('\n');
        sb.append("romFiles=").append(romFiles.size()).append('\n');
        for (int i = 0; i < romFiles.size(); i++) {
            sb.append(" ROM: ").append(romFiles.get(i).getAbsolutePath()).append('\n');
        }
        File[] root = ext.listFiles();
        sb.append("extRoot=");
        if (root == null) {
            sb.append("null");
        } else {
            sb.append(root.length).append(" entries");
            int show = Math.min(root.length, 25);
            for (int i = 0; i < show; i++) {
                File f = root[i];
                sb.append("\n ").append(f.isDirectory() ? "D" : (f.isFile() ? "F" : "?")).append(":").append(f.getName());
            }
            if (root.length > show)
                sb.append("\n ...");
        }
        File[] internal = getFilesDir().listFiles();
        sb.append("\ninternalRoot=").append(internal == null ? "null" : String.valueOf(internal.length));
        try {
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader("/proc/cpuinfo"));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("Features")) {
                    sb.append("\n").append(line);
                    break;
                }
            }
            br.close();
        } catch (Exception e) {
            // ignore: diagnostics only
        }
        return sb.toString();
    }

    private void collect(File dir, ArrayList<String> names, int depth, int[] budget) {
        if (dir == null || depth < 0 || budget[0] > 10000)
            return;
        File[] files = dir.listFiles();
        if (files == null)
            return;
        // Phase 1: files in this directory first, before recursing anywhere.
        // (Camera SD cards contain huge DCIM/PRIVATE trees; recursing into
        // them interleaved with the root listing can exhaust the budget
        // before a ROM at the root is ever visited.)
        for (int i = 0; i < files.length; i++) {
            if (++budget[0] > 10000)
                return;
            File f = files[i];
            String lower = f.getName().toLowerCase();
            boolean romName = lower.endsWith(".gb") || lower.endsWith(".gbc") || lower.endsWith(".rom");
            // Do not require isFile(): some camera storage mounts report
            // unusual file types. A directory literally named "*.gbc" is
            // far less likely than a misreported regular file.
            if (romName && !romFiles.contains(f)) {
                romFiles.add(f);
                names.add(f.getName());
            }
        }
        // Phase 2: recurse into subdirectories (skipping camera media trees).
        if (depth == 0)
            return;
        for (int i = 0; i < files.length; i++) {
            File f = files[i];
            if (!f.isDirectory())
                continue;
            String n = f.getName();
            if (n.equals("DCIM") || n.equals("PRIVATE") || n.equals("MP_ROOT")
                    || n.equals("AVF_INFO") || n.equals(".fseventsd")
                    || n.equals("System Volume Information"))
                continue;
            collect(f, names, depth - 1, budget);
        }
    }

    @Override
    public void onItemClick(AdapterView<?> adapterView, View view, int position, long id) {
        String path;
        if (hasBundledRom && position == 0) {
            path = EmuActivity.BUNDLED_ROM_PATH;
        } else {
            int i = hasBundledRom ? position - 1 : position;
            if (i < 0 || i >= romFiles.size())
                return;
            path = romFiles.get(i).getAbsolutePath();
        }
        Intent intent = new Intent(this, EmuActivity.class);
        intent.putExtra("path", path);
        startActivity(intent);
    }
}
