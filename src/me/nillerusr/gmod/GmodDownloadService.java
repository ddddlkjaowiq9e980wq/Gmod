package me.nillerusr.gmod;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import in.dragonbra.javasteam.depotdownloader.DepotDownloader;
import in.dragonbra.javasteam.depotdownloader.IDownloadListener;
import in.dragonbra.javasteam.depotdownloader.data.AppItem;
import in.dragonbra.javasteam.depotdownloader.data.DownloadItem;
import in.dragonbra.javasteam.steam.handlers.steamapps.License;

import com.valvesoftware.source.R;

/**
 * Garry's Mod(App 4000) 를 Steam CDN 에서 내려받는 포그라운드 서비스.
 * 진행 상황은 정적 STATUS 객체에 기록되고 GmodLauncherActivity 가 주기적으로 읽어 간다.
 */
public class GmodDownloadService extends Service {
	private static final String TAG = "GmodDownload";

	public static final String ACTION_START = "me.nillerusr.gmod.action.START";
	public static final String ACTION_CANCEL = "me.nillerusr.gmod.action.CANCEL";
	public static final String EXTRA_VERIFY = "verify";

	private static final String CHANNEL_ID = "gmod_download";
	private static final int NOTIF_ID = 4000;

	/** 이보다 여유 공간이 적으면 시작하지 않는다 (GMod 본체는 수 GB) */
	private static final long MIN_FREE_BYTES = 6L * 1024 * 1024 * 1024;
	private static final long MIN_FREE_RESUME_BYTES = 1024L * 1024 * 1024;

	/** 런처 UI 가 읽는 진행 상태 */
	public static final class Status {
		public volatile boolean running;
		public volatile boolean success;
		public volatile boolean cancelled;
		/** 마지막 에러 메시지 (null 이면 에러 없음) */
		public volatile String error;
		/** 사람이 읽는 현재 상태 문장 */
		public volatile String message = "";
		/** 0.0 ~ 1.0, 모르면 -1 */
		public volatile float fraction = -1f;
		/** 지금까지 받은 압축 해제 기준 바이트 합계 */
		public volatile long bytes;
	}

	public static final Status STATUS = new Status();

	private volatile Thread worker;
	private volatile DepotDownloader activeDownloader;
	private volatile boolean cancelRequested;
	private PowerManager.WakeLock wakeLock;
	private NotificationManager nm;
	private long lastNotifyMs;

	public static boolean isRunning() {
		return STATUS.running;
	}

	public static void start(Context ctx, boolean verify) {
		Intent i = new Intent(ctx, GmodDownloadService.class);
		i.setAction(ACTION_START);
		i.putExtra(EXTRA_VERIFY, verify);
		ctx.startForegroundService(i);
	}

	public static void cancel(Context ctx) {
		if (!STATUS.running)
			return;
		Intent i = new Intent(ctx, GmodDownloadService.class);
		i.setAction(ACTION_CANCEL);
		ctx.startService(i);
	}

	@Override
	public void onCreate() {
		super.onCreate();
		nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
		NotificationChannel ch = new NotificationChannel(
			CHANNEL_ID, getString(R.string.gmod_notif_channel), NotificationManager.IMPORTANCE_LOW);
		nm.createNotificationChannel(ch);
	}

	@Override
	public IBinder onBind(Intent intent) {
		return null;
	}

	@Override
	public int onStartCommand(Intent intent, int flags, int startId) {
		String action = intent == null ? null : intent.getAction();

		if (ACTION_CANCEL.equals(action)) {
			requestCancel();
			return START_NOT_STICKY;
		}

		// startForegroundService() 로 시작했으면 5초 안에 반드시 startForeground() 를 호출해야 한다.
		startForeground(NOTIF_ID, buildNotification(getString(R.string.gmod_dl_preparing), -1));

		if (worker != null && worker.isAlive())
			return START_NOT_STICKY;

		final boolean verify = intent != null && intent.getBooleanExtra(EXTRA_VERIFY, false);

		cancelRequested = false;
		STATUS.running = true;
		STATUS.success = false;
		STATUS.cancelled = false;
		STATUS.error = null;
		STATUS.fraction = -1f;
		STATUS.bytes = 0;
		STATUS.message = getString(R.string.gmod_dl_preparing);

		PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
		if (pm != null) {
			wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gmod:download");
			wakeLock.acquire(6L * 60 * 60 * 1000);
		}

		Thread t = new Thread(new Runnable() {
			@Override
			public void run() {
				runDownload(verify);
			}
		}, "GmodDownload");
		worker = t;
		t.start();

		return START_NOT_STICKY;
	}

	@Override
	public void onDestroy() {
		super.onDestroy();
		if (wakeLock != null && wakeLock.isHeld())
			wakeLock.release();
	}

	private void requestCancel() {
		// 메인 스레드에서는 플래그와 interrupt 만 처리하고, 실제 정리(dd.close())는 작업 스레드의 finally 에서 한다.
		cancelRequested = true;
		STATUS.message = getString(R.string.gmod_dl_cancelling);
		Thread t = worker;
		if (t != null)
			t.interrupt();
	}

	// ------------------------------------------------------------------ download

	private void runDownload(boolean verify) {
		final Status st = STATUS;
		final Collector collector = new Collector();
		DepotDownloader dd = null;

		try {
			SteamSession session = SteamSession.get();
			if (session.getState() != SteamSession.State.LOGGED_IN)
				throw new IllegalStateException(getString(R.string.gmod_need_login));

			update(getString(R.string.gmod_dl_licenses), -1f);
			List<License> licenses = session.awaitLicenses(90);

			File dir = GmodConfig.getInstallDir(this);
			if (!dir.isDirectory() && !dir.mkdirs())
				throw new IllegalStateException(getString(R.string.gmod_dl_mkdir_failed, dir.getAbsolutePath()));

			// 새로 설치할 때만 넉넉한 공간을 요구하고, 이어받기 / 갱신은 최소한만 확인한다.
			String[] existing = dir.list();
			boolean fresh = existing == null || existing.length == 0;
			long need = fresh ? MIN_FREE_BYTES : MIN_FREE_RESUME_BYTES;
			long free = GmodConfig.getFreeBytes(dir);
			if (free < need) {
				throw new IllegalStateException(getString(R.string.gmod_low_space,
					GmodConfig.formatBytes(free), GmodConfig.formatBytes(need)));
			}

			// 이어받기 / 갱신 중에는 완료 표시를 지워서 중간에 끊겨도 "설치됨" 으로 오인하지 않게 한다.
			GmodConfig.clearCompleteMarker(this);

			dd = new DepotDownloader(session.getClient(), licenses);
			activeDownloader = dd;
			dd.addListener(collector);

			// 인자: appId, installToGameNameDirectory, installDirectory, branch, branchPassword,
			//       downloadAllPlatforms, os, downloadAllArchs, osArch, downloadAllLanguages, language,
			//       lowViolence, depot, manifest, verify, downloadManifestOnly
			//
			// os = "windows": 모든 플랫폼 공용 콘텐츠 depot + Windows depot 을 받는다.
			//                 (GMod 의 게임 데이터(vpk/맵/머티리얼/루아)는 OS 와 무관한 내용이다.)
			AppItem item = new AppItem(
				GmodConfig.APP_ID,
				false,
				dir.getAbsolutePath(),
				"public",
				null,
				false,
				"windows",
				true,
				null,
				false,
				"koreana",
				false,
				new ArrayList<Integer>(),
				new ArrayList<Long>(),
				verify,
				false);

			update(getString(R.string.gmod_dl_starting), -1f);
			dd.add(item);
			dd.finishAdding();

			// 1.8.0 의 DepotDownloader 는 실패 시 getCompletion() 을 완료시키지 않으므로
			// 리스너가 보내는 완료 / 실패 신호를 기다린다. (get() 은 interrupt 가능 → 취소 가능)
			collector.done.get();

			if (cancelRequested)
				throw new InterruptedException("cancelled");

			if (collector.failure != null)
				throw new RuntimeException(SteamSession.describe(collector.failure), collector.failure);

			GmodConfig.writeCompleteMarker(this);
			GmodConfig.syncEnginePrefs(this);

			st.success = true;
			st.fraction = 1f;
			st.message = getString(R.string.gmod_download_done);
		} catch (InterruptedException e) {
			st.cancelled = true;
			st.message = getString(R.string.gmod_dl_cancelled);
		} catch (Throwable e) {
			if (cancelRequested) {
				st.cancelled = true;
				st.message = getString(R.string.gmod_dl_cancelled);
			} else {
				Log.e(TAG, "download failed", e);
				String m = SteamSession.describe(e);
				st.error = m;
				st.message = getString(R.string.gmod_download_failed, m);
			}
		} finally {
			activeDownloader = null;
			if (dd != null) {
				try {
					dd.removeListener(collector);
					dd.close();
				} catch (Exception ignored) {
				}
			}
			st.running = false;
			worker = null;

			// 결과 알림을 남기고 포그라운드에서 내려온다
			stopForeground(false);
			Notification done = new Notification.Builder(this, CHANNEL_ID)
				.setSmallIcon(R.drawable.ic_launcher)
				.setContentTitle(getString(R.string.gmod_notif_title))
				.setContentText(st.message)
				.setContentIntent(openLauncherIntent())
				.setAutoCancel(true)
				.setOngoing(false)
				.build();
			nm.notify(NOTIF_ID, done);
			stopSelf();
		}
	}

	private void update(String message, float fraction) {
		STATUS.message = message;
		if (fraction >= 0f)
			STATUS.fraction = fraction;
		long now = System.currentTimeMillis();
		if (now - lastNotifyMs < 1000L)
			return;
		lastNotifyMs = now;
		int pct = fraction < 0f ? -1 : Math.min(100, Math.round(fraction * 100f));
		nm.notify(NOTIF_ID, buildNotification(message, pct));
	}

	private PendingIntent openLauncherIntent() {
		Intent open = new Intent(this, GmodLauncherActivity.class);
		open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
		return PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
	}

	private Notification buildNotification(String text, int percent) {
		Intent cancel = new Intent(this, GmodDownloadService.class);
		cancel.setAction(ACTION_CANCEL);
		PendingIntent cancelPi = PendingIntent.getService(
			this, 1, cancel, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

		Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
			.setSmallIcon(R.drawable.ic_launcher)
			.setContentTitle(getString(R.string.gmod_notif_title))
			.setContentText(text)
			.setOngoing(true)
			.setOnlyAlertOnce(true)
			.setContentIntent(openLauncherIntent())
			.addAction(new Notification.Action.Builder(
				Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
				getString(R.string.gmod_cancel),
				cancelPi).build());

		if (percent >= 0)
			b.setProgress(100, percent, false);
		else
			b.setProgress(0, 0, true);

		return b.build();
	}

	// ------------------------------------------------------------------ listener

	/** DepotDownloader 이벤트를 STATUS 에 반영하고 완료 / 실패를 알려 주는 리스너 */
	private final class Collector implements IDownloadListener {
		final CompletableFuture<Void> done = new CompletableFuture<Void>();
		volatile Throwable failure;

		private final Map<Integer, Long> depotBytes = new HashMap<Integer, Long>();

		private void publish(int depotId, float depotFraction) {
			long total = 0;
			synchronized (depotBytes) {
				for (Long v : depotBytes.values())
					total += v;
			}
			STATUS.bytes = total;
			String text = getString(R.string.gmod_dl_progress,
				depotId, Math.round(depotFraction * 1000f) / 10f, GmodConfig.formatBytes(total));
			update(text, depotFraction);
		}

		@Override
		public void onItemAdded(DownloadItem item) {
		}

		@Override
		public void onDownloadStarted(DownloadItem item) {
			update(getString(R.string.gmod_dl_manifest), -1f);
		}

		@Override
		public void onDownloadCompleted(DownloadItem item) {
			done.complete(null);
		}

		@Override
		public void onDownloadFailed(DownloadItem item, Throwable error) {
			failure = error;
			done.complete(null);
		}

		@Override
		public void onStatusUpdate(String message) {
			STATUS.message = message;
		}

		@Override
		public void onFileCompleted(int depotId, String fileName, float depotPercentComplete) {
			STATUS.message = fileName;
			STATUS.fraction = depotPercentComplete;
		}

		@Override
		public void onChunkCompleted(int depotId, float depotPercentComplete, long compressedBytes, long uncompressedBytes) {
			synchronized (depotBytes) {
				depotBytes.put(depotId, uncompressedBytes);
			}
			publish(depotId, depotPercentComplete);
		}

		@Override
		public void onDepotCompleted(int depotId, long compressedBytes, long uncompressedBytes) {
			synchronized (depotBytes) {
				depotBytes.put(depotId, uncompressedBytes);
			}
			publish(depotId, 1f);
		}
	}
}
