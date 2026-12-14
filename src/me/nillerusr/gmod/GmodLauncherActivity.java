package me.nillerusr.gmod;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.concurrent.CompletableFuture;

import org.libsdl.app.SDLActivity;
import me.nillerusr.LauncherActivity;
import com.valvesoftware.source.R;

/**
 * Garry's mod(android) 메인 화면.
 *
 *   Steam 로그인  ->  Garry's Mod 다운로드  ->  srceng(SDLActivity) 로 실행
 */
public class GmodLauncherActivity extends Activity implements SteamSession.PromptHandler {

	private static final int COLOR_BG = 0xFF16181C;
	private static final int COLOR_CARD = 0xFF22262C;
	private static final int COLOR_FIELD = 0xFF2E333B;
	private static final int COLOR_ACCENT = 0xFF4DA3FF;
	private static final int COLOR_ACCENT_DARK = 0xFF2F6FB3;
	private static final int COLOR_TEXT = 0xFFEDEDED;
	private static final int COLOR_MUTED = 0xFF9AA3AD;
	private static final int COLOR_DANGER = 0xFFE5534B;
	private static final int COLOR_DISABLED = 0xFF3A3F47;

	private final Handler ui = new Handler(Looper.getMainLooper());

	private SteamSession steam;

	private LinearLayout loginForm;
	private EditText userEdit, passEdit;
	private Button loginBtn, logoutBtn;
	private TextView accountStatus;

	private TextView gameStatus, progressText, freeSpaceText;
	private ProgressBar progressBar;
	private Button installBtn, cancelBtn, playBtn;

	private EditText installDirEdit, argsEdit;

	private AlertDialog promptDialog;

	private final Runnable tick = new Runnable() {
		@Override
		public void run() {
			refreshUi();
			ui.postDelayed(this, 500);
		}
	};

	// ------------------------------------------------------------------ lifecycle

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);

		steam = SteamSession.get();
		steam.init(this);

		setContentView(buildUi());

		installDirEdit.setText(GmodConfig.getInstallDir(this).getAbsolutePath());
		argsEdit.setText(GmodConfig.getLaunchArgs(this));

		steam.setPromptHandler(this);

		// 저장된 로그인이 있으면 자동 로그인 (프로세스 시작 직후에만)
		if (steam.getState() == SteamSession.State.LOGGED_OUT && steam.hasSavedLogin())
			steam.loginWithSavedToken();

		refreshUi();
	}

	@Override
	protected void onResume() {
		super.onResume();
		ui.post(tick);
	}

	@Override
	protected void onPause() {
		ui.removeCallbacks(tick);
		saveSettings();
		super.onPause();
	}

	@Override
	protected void onDestroy() {
		steam.setPromptHandler(null);
		dismissPrompt();
		super.onDestroy();
	}

	// ------------------------------------------------------------------ UI construction

	private int dp(int v) {
		return Math.round(v * getResources().getDisplayMetrics().density);
	}

	private GradientDrawable rounded(int color, int radiusDp) {
		GradientDrawable d = new GradientDrawable();
		d.setColor(color);
		d.setCornerRadius(dp(radiusDp));
		return d;
	}

	private TextView text(String s, int sp, int color, boolean bold) {
		TextView t = new TextView(this);
		t.setText(s);
		t.setTextSize(sp);
		t.setTextColor(color);
		if (bold)
			t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
		return t;
	}

	private LinearLayout card(String title) {
		LinearLayout c = new LinearLayout(this);
		c.setOrientation(LinearLayout.VERTICAL);
		c.setBackground(rounded(COLOR_CARD, 12));
		c.setPadding(dp(16), dp(14), dp(16), dp(16));
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		lp.topMargin = dp(12);
		c.setLayoutParams(lp);

		TextView t = text(title, 13, COLOR_ACCENT, true);
		t.setAllCaps(true);
		t.setPadding(0, 0, 0, dp(8));
		c.addView(t);
		return c;
	}

	private EditText field(String hint, int inputType) {
		EditText e = new EditText(this);
		e.setHint(hint);
		e.setHintTextColor(COLOR_MUTED);
		e.setTextColor(COLOR_TEXT);
		e.setTextSize(15);
		e.setSingleLine(true);
		e.setInputType(inputType);
		e.setBackground(rounded(COLOR_FIELD, 8));
		e.setPadding(dp(12), dp(10), dp(12), dp(10));
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		lp.topMargin = dp(8);
		e.setLayoutParams(lp);
		return e;
	}

	private Button button(String label, int color, View.OnClickListener l) {
		Button b = new Button(this);
		b.setText(label);
		b.setAllCaps(false);
		b.setTextColor(Color.WHITE);
		b.setTextSize(15);
		b.setMinHeight(dp(48));
		b.setBackground(rounded(color, 10));
		b.setOnClickListener(l);
		LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
		lp.topMargin = dp(10);
		b.setLayoutParams(lp);
		return b;
	}

	private void styleButton(Button b, boolean enabled, int enabledColor) {
		b.setEnabled(enabled);
		b.setBackground(rounded(enabled ? enabledColor : COLOR_DISABLED, 10));
		b.setTextColor(enabled ? Color.WHITE : COLOR_MUTED);
	}

	private View buildUi() {
		ScrollView scroll = new ScrollView(this);
		scroll.setBackgroundColor(COLOR_BG);
		scroll.setFillViewport(true);

		LinearLayout root = new LinearLayout(this);
		root.setOrientation(LinearLayout.VERTICAL);
		root.setPadding(dp(16), dp(20), dp(16), dp(24));
		scroll.addView(root, new ScrollView.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

		// ---- header
		root.addView(text(getString(R.string.gmod_title), 24, COLOR_TEXT, true));
		TextView sub = text(getString(R.string.gmod_subtitle), 13, COLOR_MUTED, false);
		sub.setPadding(0, dp(2), 0, dp(4));
		root.addView(sub);

		// ---- Steam account
		LinearLayout accountCard = card(getString(R.string.gmod_card_account));
		accountStatus = text("", 15, COLOR_TEXT, false);
		accountCard.addView(accountStatus);

		loginForm = new LinearLayout(this);
		loginForm.setOrientation(LinearLayout.VERTICAL);
		userEdit = field(getString(R.string.gmod_username_hint),
			InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
		passEdit = field(getString(R.string.gmod_password_hint),
			InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
		loginForm.addView(userEdit);
		loginForm.addView(passEdit);
		loginBtn = button(getString(R.string.gmod_login), COLOR_ACCENT_DARK, new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				doLogin();
			}
		});
		loginForm.addView(loginBtn);
		TextView note = text(getString(R.string.gmod_password_note), 12, COLOR_MUTED, false);
		note.setPadding(0, dp(8), 0, 0);
		loginForm.addView(note);
		accountCard.addView(loginForm);

		logoutBtn = button(getString(R.string.gmod_logout), COLOR_FIELD, new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				GmodDownloadService.cancel(GmodLauncherActivity.this);
				dismissPrompt();
				steam.logout();
				refreshUi();
			}
		});
		accountCard.addView(logoutBtn);
		root.addView(accountCard);

		// ---- Game
		LinearLayout gameCard = card(getString(R.string.gmod_card_game));
		gameStatus = text("", 15, COLOR_TEXT, false);
		gameCard.addView(gameStatus);
		freeSpaceText = text("", 12, COLOR_MUTED, false);
		freeSpaceText.setPadding(0, dp(4), 0, 0);
		gameCard.addView(freeSpaceText);

		progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
		progressBar.setMax(1000);
		LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
			ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
		plp.topMargin = dp(12);
		progressBar.setLayoutParams(plp);
		gameCard.addView(progressBar);

		progressText = text("", 12, COLOR_MUTED, false);
		progressText.setPadding(0, dp(6), 0, 0);
		gameCard.addView(progressText);

		installBtn = button("", COLOR_ACCENT_DARK, new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				doInstall();
			}
		});
		gameCard.addView(installBtn);

		cancelBtn = button(getString(R.string.gmod_cancel), COLOR_DANGER, new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				GmodDownloadService.cancel(GmodLauncherActivity.this);
			}
		});
		gameCard.addView(cancelBtn);

		playBtn = button(getString(R.string.gmod_play), COLOR_ACCENT, new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				doPlay();
			}
		});
		playBtn.setTextSize(18);
		playBtn.setMinHeight(dp(56));
		gameCard.addView(playBtn);
		root.addView(gameCard);

		// ---- Settings
		LinearLayout setCard = card(getString(R.string.gmod_card_settings));
		setCard.addView(text(getString(R.string.gmod_install_dir), 13, COLOR_MUTED, false));
		installDirEdit = field("", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
		setCard.addView(installDirEdit);

		TextView argsLabel = text(getString(R.string.gmod_launch_args), 13, COLOR_MUTED, false);
		argsLabel.setPadding(0, dp(12), 0, 0);
		setCard.addView(argsLabel);
		argsEdit = field(GmodConfig.DEFAULT_ARGS, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
		setCard.addView(argsEdit);

		setCard.addView(button(getString(R.string.gmod_advanced), COLOR_FIELD, new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				saveSettings();
				startActivity(new Intent(GmodLauncherActivity.this, LauncherActivity.class));
			}
		}));
		root.addView(setCard);

		TextView foot = text(getString(R.string.gmod_footer), 11, COLOR_MUTED, false);
		foot.setGravity(Gravity.CENTER_HORIZONTAL);
		foot.setPadding(0, dp(16), 0, 0);
		root.addView(foot);

		return scroll;
	}

	// ------------------------------------------------------------------ actions

	private void saveSettings() {
		if (installDirEdit == null || argsEdit == null)
			return;
		GmodConfig.setInstallDir(this, installDirEdit.getText().toString());
		GmodConfig.setLaunchArgs(this, argsEdit.getText().toString());
	}

	private void doLogin() {
		String u = userEdit.getText().toString().trim();
		String p = passEdit.getText().toString();
		if (u.isEmpty() || p.isEmpty()) {
			Toast.makeText(this, R.string.gmod_login_empty, Toast.LENGTH_SHORT).show();
			return;
		}
		passEdit.setText("");
		steam.loginWithPassword(u, p);
		refreshUi();
	}

	private void doInstall() {
		saveSettings();

		if (steam.getState() != SteamSession.State.LOGGED_IN) {
			Toast.makeText(this, R.string.gmod_need_login, Toast.LENGTH_LONG).show();
			return;
		}
		if (GmodDownloadService.isRunning())
			return;

		File dir = GmodConfig.getInstallDir(this);
		if (!dir.isDirectory() && !dir.mkdirs()) {
			Toast.makeText(this, getString(R.string.gmod_dl_mkdir_failed, dir.getAbsolutePath()), Toast.LENGTH_LONG).show();
			return;
		}

		boolean verify = GmodConfig.getInstallState(this) != GmodConfig.InstallState.NONE;
		GmodDownloadService.start(this, verify);
		refreshUi();
	}

	private void doPlay() {
		saveSettings();

		if (GmodConfig.getInstallState(this) == GmodConfig.InstallState.NONE) {
			Toast.makeText(this, R.string.gmod_not_installed, Toast.LENGTH_LONG).show();
			return;
		}

		// 엔진이 읽는 prefs(gamepath / gamedir / argv)를 맞춘 뒤 srceng(SDLActivity) 실행
		GmodConfig.syncEnginePrefs(this);

		Intent intent = new Intent(this, SDLActivity.class);
		intent.putExtra("gamedir", GmodConfig.GAME_DIR);
		intent.putExtra("argv", GmodConfig.getLaunchArgs(this));
		intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
		startActivity(intent);
	}

	// ------------------------------------------------------------------ state -> UI

	private void refreshUi() {
		if (accountStatus == null)
			return;

		SteamSession.State st = steam.getState();
		boolean loggedIn = st == SteamSession.State.LOGGED_IN;
		boolean busy = st == SteamSession.State.CONNECTING || st == SteamSession.State.AUTHENTICATING;

		switch (st) {
			case LOGGED_IN: {
				String name = steam.getAccountName();
				accountStatus.setText(getString(R.string.gmod_logged_in_as, name == null ? "" : name));
				accountStatus.setTextColor(COLOR_TEXT);
				break;
			}
			case CONNECTING:
				accountStatus.setText(R.string.gmod_connecting);
				accountStatus.setTextColor(COLOR_MUTED);
				break;
			case AUTHENTICATING:
				accountStatus.setText(R.string.gmod_authenticating);
				accountStatus.setTextColor(COLOR_MUTED);
				break;
			case ERROR:
				accountStatus.setText(getString(R.string.gmod_login_failed, steam.getMessage()));
				accountStatus.setTextColor(COLOR_DANGER);
				break;
			default:
				accountStatus.setText(R.string.gmod_not_logged_in);
				accountStatus.setTextColor(COLOR_MUTED);
				break;
		}

		loginForm.setVisibility(loggedIn || busy ? View.GONE : View.VISIBLE);
		logoutBtn.setVisibility(st == SteamSession.State.LOGGED_OUT ? View.GONE : View.VISIBLE);
		logoutBtn.setText(loggedIn ? R.string.gmod_logout : R.string.gmod_login_cancel);

		// ---- game card
		GmodDownloadService.Status d = GmodDownloadService.STATUS;
		boolean running = d.running;
		GmodConfig.InstallState inst = GmodConfig.getInstallState(this);

		File dir = GmodConfig.getInstallDir(this);
		freeSpaceText.setText(getString(R.string.gmod_free_space,
			GmodConfig.formatBytes(GmodConfig.getFreeBytes(dir))));

		if (running) {
			gameStatus.setText(R.string.gmod_downloading);
			gameStatus.setTextColor(COLOR_TEXT);
		} else if (d.error != null) {
			gameStatus.setText(getString(R.string.gmod_download_failed, d.error));
			gameStatus.setTextColor(COLOR_DANGER);
		} else if (inst == GmodConfig.InstallState.COMPLETE) {
			gameStatus.setText(getString(R.string.gmod_installed, dir.getAbsolutePath()));
			gameStatus.setTextColor(COLOR_TEXT);
		} else if (inst == GmodConfig.InstallState.FILES_PRESENT) {
			gameStatus.setText(getString(R.string.gmod_files_present, dir.getAbsolutePath()));
			gameStatus.setTextColor(COLOR_TEXT);
		} else {
			gameStatus.setText(R.string.gmod_not_installed);
			gameStatus.setTextColor(COLOR_MUTED);
		}

		progressBar.setVisibility(running ? View.VISIBLE : View.GONE);
		progressText.setVisibility(running ? View.VISIBLE : View.GONE);
		if (running) {
			float f = d.fraction;
			if (f < 0f) {
				progressBar.setIndeterminate(true);
			} else {
				progressBar.setIndeterminate(false);
				progressBar.setProgress(Math.round(f * 1000f));
			}
			progressText.setText(d.message);
		}

		installBtn.setText(inst == GmodConfig.InstallState.NONE
			? R.string.gmod_install : R.string.gmod_update_verify);
		styleButton(installBtn, loggedIn && !running, COLOR_ACCENT_DARK);

		cancelBtn.setVisibility(running ? View.VISIBLE : View.GONE);

		styleButton(playBtn, inst != GmodConfig.InstallState.NONE && !running, COLOR_ACCENT);
	}

	// ------------------------------------------------------------------ Steam Guard prompts

	private void dismissPrompt() {
		if (promptDialog != null) {
			try {
				promptDialog.dismiss();
			} catch (Exception ignored) {
			}
			promptDialog = null;
		}
	}

	@Override
	public void onDeviceCode(final boolean previousCodeWasIncorrect, final CompletableFuture<String> result) {
		ui.post(new Runnable() {
			@Override
			public void run() {
				showCodeDialog(getString(R.string.gmod_guard_device_msg), previousCodeWasIncorrect, result);
			}
		});
	}

	@Override
	public void onEmailCode(final String email, final boolean previousCodeWasIncorrect, final CompletableFuture<String> result) {
		ui.post(new Runnable() {
			@Override
			public void run() {
				showCodeDialog(getString(R.string.gmod_guard_email_msg, email == null ? "" : email),
					previousCodeWasIncorrect, result);
			}
		});
	}

	@Override
	public void onDeviceConfirmation(final CompletableFuture<Boolean> result) {
		ui.post(new Runnable() {
			@Override
			public void run() {
				if (isFinishing() || result.isDone())
					return;
				dismissPrompt();
				promptDialog = new AlertDialog.Builder(GmodLauncherActivity.this)
					.setTitle(R.string.gmod_guard_title)
					.setMessage(R.string.gmod_guard_confirm_msg)
					.setCancelable(false)
					.setPositiveButton(R.string.gmod_guard_approve_app, new DialogInterface.OnClickListener() {
						@Override
						public void onClick(DialogInterface dialog, int which) {
							result.complete(Boolean.TRUE);
						}
					})
					.setNeutralButton(R.string.gmod_guard_enter_code, new DialogInterface.OnClickListener() {
						@Override
						public void onClick(DialogInterface dialog, int which) {
							result.complete(Boolean.FALSE);
						}
					})
					.setNegativeButton(R.string.gmod_cancel, new DialogInterface.OnClickListener() {
						@Override
						public void onClick(DialogInterface dialog, int which) {
							result.cancel(true);
						}
					})
					.show();
			}
		});
	}

	private void showCodeDialog(String message, boolean wrong, final CompletableFuture<String> result) {
		if (isFinishing() || result.isDone())
			return;
		dismissPrompt();

		final EditText input = new EditText(this);
		input.setSingleLine(true);
		input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
			| InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
		input.setGravity(Gravity.CENTER);
		input.setTextSize(22);

		LinearLayout box = new LinearLayout(this);
		box.setOrientation(LinearLayout.VERTICAL);
		box.setPadding(dp(20), dp(8), dp(20), 0);
		box.addView(input);

		String full = wrong ? getString(R.string.gmod_guard_wrong) + "\n\n" + message : message;

		promptDialog = new AlertDialog.Builder(this)
			.setTitle(R.string.gmod_guard_title)
			.setMessage(full)
			.setView(box)
			.setCancelable(false)
			.setPositiveButton(R.string.gmod_ok, new DialogInterface.OnClickListener() {
				@Override
				public void onClick(DialogInterface dialog, int which) {
					result.complete(input.getText().toString().trim());
				}
			})
			.setNegativeButton(R.string.gmod_cancel, new DialogInterface.OnClickListener() {
				@Override
				public void onClick(DialogInterface dialog, int which) {
					result.cancel(true);
				}
			})
			.show();
	}
}
