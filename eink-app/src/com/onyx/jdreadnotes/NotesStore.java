package com.onyx.jdreadnotes;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 本地持久化：把备忘录存成 JSON 数组，最多保留 MAX 条 */
public class NotesStore {
    private static final String PREF = "notes_pref";
    private static final String KEY = "items";
    public static final int MAX = 200;
    private SharedPreferences sp;

    public NotesStore(Context c) {
        sp = c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public JSONArray all() {
        try {
            String s = sp.getString(KEY, "[]");
            return new JSONArray(s);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    public void save(JSONArray arr) {
        try {
            sp.edit().putString(KEY, arr.toString()).commit();
        } catch (Exception e) {
        }
    }

    /** 新增一条，返回完整数组。text 去掉首尾空白，空内容忽略 */
    public JSONArray add(String text) {
        if (text == null) text = "";
        text = text.trim();
        JSONArray arr = all();
        if (text.length() == 0) return arr;
        JSONObject o = new JSONObject();
        try {
            o.put("id", System.currentTimeMillis());
            o.put("text", text);
            o.put("time", new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date()));
        } catch (Exception e) {
        }
        arr.put(o);
        while (arr.length() > MAX) arr.remove(0);
        save(arr);
        return arr;
    }

    public void clear() {
        save(new JSONArray());
    }

    public void remove(String id) {
        JSONArray arr = all();
        JSONArray next = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject o = arr.getJSONObject(i);
                if (!String.valueOf(o.optLong("id")).equals(id)) next.put(o);
            } catch (Exception e) {
            }
        }
        save(next);
    }
}
