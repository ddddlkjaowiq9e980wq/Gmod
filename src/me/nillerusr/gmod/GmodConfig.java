package me.nillerusr.gmod;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;

/**
 * Garry's Mod 설치 경로 / 설정 / 엔진 설정 동기화.
 *
 * srceng 엔진(ValveActivity2)은 SharedPreferences "mod" 의 gamepath / gamedir / argv 를 읽는다.
 * 이 클래스가 그 값을 런처 설정과 맞춰 준다.
 */
public final class GmodConfig {
	private GmodConfig() {}

	/** Steam App ID: Garry's Mod */
	public static final int APP_ID = 4000;

	/** Source 게임 디렉터리 이름 (-game garrysmod) */
	public static final String GAME_DIR = "garrysmod";

	/** srceng 엔진이 읽는 prefs 파일 이름 (LauncherActivity / ValveActivity2 와 동일) */
	public static final String ENGINE_PREFS = "mod";

	private static final String LAUNCHER_PREFS = "gmod_launcher";
	private static final String KEY_INSTALL_DIR = "install_dir";

	/** 다운로드가 끝까지 성공했을 때 설치 폴더에 만들어 두는 표시 파일 */
	private static final String MARKER_NAME = ".gmod_install_complete";

	public static final String DEFAULT_ARGS = "-console";

	public enum InstallState {
		/** garrysmod/gameinfo.txt 없음 */
		NONE,
		/** 파일은 있으나 완료 표시가 없음 (수동 복사 / 중단된 다운로드) */
		FILES_PRESENT,
		/** 런처 다운로드가 정상 완료됨 */
		COMPLETE
	}

	/** 앱 전용 외부 저장소 (권한 불필요, 앱 삭제 시 함께 삭제됨) 아래 기본 설치 경로 */
	public static File getDefaultInstallDir(Context ctx) {
		File base = ctx.getExternalFilesDir(null);
		if (base == null)
			base = ctx.getFilesDir();
		return new File(base, "GarrysMod");
	}

	public static File getInstallDir(Context ctx) {
		SharedPreferences p = ctx.getSharedPreferences(LAUNCHER_PREFS, Context.MODE_PRIVATE);
		String s = p.getString(KEY_INSTALL_DIR, null);
		if (s == null || s.trim().isEmpty())
			return getDefaultInstallDir(ctx);
		return new File(s.trim());
	}

	public static void setInstallDir(Context ctx, String path) {
		SharedPreferences.Editor e = ctx.getSharedPreferences(LAUNCHER_PREFS, Context.MODE_PRIVATE).edit();
		if (path == null || path.trim().isEmpty())
			e.remove(KEY_INSTALL_DIR);
		else
			e.putString(KEY_INSTALL_DIR, path.trim());
		e.apply();
	}

	public static String getLaunchArgs(Context ctx) {
		SharedPreferences p = ctx.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE);
		return p.getString("argv", DEFAULT_ARGS);
	}

	public static void setLaunchArgs(Context ctx, String args) {
		ctx.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE).edit()
			.putString("argv", args == null ? "" : args.trim())
			.apply();
	}

	private static File findIgnoreCase(File dir, String name) {
		File direct = new File(dir, name);
		if (direct.exists())
			return direct;
		File[] list = dir.listFiles();
		if (list == null)
			return null;
		for (File f : list) {
			if (f.getName().equalsIgnoreCase(name))
				return f;
		}
		return null;
	}

	public static InstallState getInstallState(Context ctx) {
		File root = getInstallDir(ctx);
		if (!root.isDirectory())
			return InstallState.NONE;

		File gameDir = findIgnoreCase(root, GAME_DIR);
		if (gameDir == null || !gameDir.isDirectory())
			return InstallState.NONE;

		File gameinfo = findIgnoreCase(gameDir, "gameinfo.txt");
		if (gameinfo == null || !gameinfo.isFile())
			return InstallState.NONE;

		if (new File(root, MARKER_NAME).isFile())
			return InstallState.COMPLETE;
		return InstallState.FILES_PRESENT;
	}

	public static void writeCompleteMarker(Context ctx) {
		File marker = new File(getInstallDir(ctx), MARKER_NAME);
		FileWriter w = null;
		try {
			w = new FileWriter(marker, false);
			w.write(Long.toString(System.currentTimeMillis()));
		} catch (IOException ignored) {
		} finally {
			if (w != null) {
				try {
					w.close();
				} catch (IOException ignored) {
				}
			}
		}
	}

	public static void clearCompleteMarker(Context ctx) {
		File marker = new File(getInstallDir(ctx), MARKER_NAME);
		if (marker.exists())
			marker.delete();
	}

	/**
	 * srceng 엔진이 읽는 prefs 에 설치 경로와 게임 디렉터리를 기록한다.
	 * ValveActivity2.preInit() 은 gamepath 아래에 gameinfo.txt 가 든 하위 폴더가 있고,
	 * gamepath/gamedir/gameinfo.txt 가 있어야 통과한다. (GarrysMod/garrysmod/gameinfo.txt)
	 */
	public static void syncEnginePrefs(Context ctx) {
		SharedPreferences p = ctx.getSharedPreferences(ENGINE_PREFS, Context.MODE_PRIVATE);
		SharedPreferences.Editor e = p.edit();
		e.putString("gamepath", getInstallDir(ctx).getAbsolutePath());
		e.putString("gamedir", GAME_DIR);
		e.putBoolean("rodir", false);
		if (!p.contains("argv"))
			e.putString("argv", DEFAULT_ARGS);
		e.commit();
	}

	/** 경로 또는 그 상위 중 실제로 존재하는 폴더의 여유 공간 (bytes) */
	public static long getFreeBytes(File dir) {
		File probe = dir;
		while (probe != null && !probe.exists())
			probe = probe.getParentFile();
		if (probe == null)
			return 0;
		return probe.getUsableSpace();
	}

	public static String formatBytes(long bytes) {
		if (bytes < 1024L)
			return bytes + " B";
		double v = bytes;
		String[] unit = {"KB", "MB", "GB", "TB"};
		int i = -1;
		while (v >= 1024.0 && i < unit.length - 1) {
			v /= 1024.0;
			i++;
		}
		return String.format(java.util.Locale.US, "%.1f %s", v, unit[i]);
	}
}
