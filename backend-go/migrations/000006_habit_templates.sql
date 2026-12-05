INSERT INTO public.habit_template (code, category, name, name_id, emoji, daily_target_minutes, weekdays) VALUES
    ('prayer_fajr', 'Prayer', 'Fajr prayer', 'Salat Subuh', '🕌', NULL, NULL),
    ('prayer_dhuhr', 'Prayer', 'Dhuhr prayer', 'Salat Zuhur', '🕌', NULL, NULL),
    ('prayer_asr', 'Prayer', 'Asr prayer', 'Salat Asar', '🕌', NULL, NULL),
    ('prayer_maghrib', 'Prayer', 'Maghrib prayer', 'Salat Magrib', '🕌', NULL, NULL),
    ('prayer_isha', 'Prayer', 'Isha prayer', 'Salat Isya', '🕌', NULL, NULL),
    ('prayer_duha', 'Prayer', 'Duha prayer', 'Salat Duha', '🕌', NULL, NULL),
    ('short_break', 'Rest and care', 'Short break', 'Istirahat singkat', '⏸️', 5, NULL),
    ('screen_break', 'Rest and care', 'Screen break', 'Istirahat dari layar', '👀', 5, NULL),
    ('make_bed', 'Home and errands', 'Make the bed', 'Rapikan tempat tidur', '🛏️', 5, NULL),
    ('take_out_trash', 'Home and errands', 'Take out the trash', 'Buang sampah', '🗑️', 5, NULL),
    ('check_email', 'Learning and work', 'Check email', 'Cek email', '📧', 10, '1,2,3,4,5'),
    ('prepare_tomorrow', 'Home and errands', 'Get ready for tomorrow', 'Persiapan untuk besok', '🎒', 10, NULL)
ON CONFLICT (code) DO NOTHING;
