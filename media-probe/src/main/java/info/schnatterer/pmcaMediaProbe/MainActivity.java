package info.schnatterer.pmcaMediaProbe;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.sony.scalar.sysutil.ScalarInput;

public class MainActivity extends Activity {
    private TextView output;
    private Button runButton;
    private Thread worker;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        runButton = new Button(this);
        runButton.setText("Run read-only media probe");
        layout.addView(runButton);
        ScrollView scroll = new ScrollView(this);
        output = new TextView(this);
        output.setTextSize(16);
        output.setText("Reads Sony's media catalog and saves a report plus a few JPEG renditions.\n"
                + "Original photos and camera settings are not modified.\n"
                + "Press the center button to run. MENU/trash exits.\n");
        scroll.addView(output);
        layout.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(layout);
        runButton.requestFocus();
        runButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                startProbe();
            }
        });
    }

    private void startProbe() {
        runButton.setText("Running... MENU/trash requests cancellation");
        runButton.setEnabled(false);
        output.setText("Starting " + BuildConfig.VERSION_NAME + "...\n");
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                new NativeMediaProbe(getApplicationContext(), new NativeMediaProbe.Listener() {
                    @Override
                    public void onMessage(final String message) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (!isFinishing()) {
                                    output.append(message + "\n");
                                }
                            }
                        });
                    }
                }).run();
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!isFinishing()) {
                            runButton.setText("Finished. Run again (new report folder)");
                            runButton.setEnabled(true);
                        }
                    }
                });
            }
        }, "pmca-media-probe");
        worker.start();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        int scanCode = event.getScanCode();
        if (scanCode == ScalarInput.ISV_KEY_DELETE || scanCode == ScalarInput.ISV_KEY_MENU
                || scanCode == ScalarInput.ISV_KEY_SK2) {
            finish();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        if (worker != null) {
            worker.interrupt();
        }
        super.onDestroy();
    }
}
