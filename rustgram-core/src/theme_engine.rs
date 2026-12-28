#[derive(uniffi::Record, Clone, Debug)]
pub struct RustThemePreset {
    pub id: String,
    pub name: String,
    pub dark: bool,
    pub canvas_argb: u32,
    pub surface_argb: u32,
    pub card_argb: u32,
    pub text_primary_argb: u32,
    pub text_secondary_argb: u32,
    pub accent_argb: u32,
    pub bubble_out_argb: u32,
    pub bubble_in_argb: u32,
    pub action_bar_argb: u32,
    pub divider_argb: u32,
}

#[derive(uniffi::Record, Clone, Debug)]
pub struct RustThemeStyleSheet {
    pub style_id: u8,
    pub dark: bool,
    pub card_radius_dp: f32,
    pub bubble_radius_dp: f32,
    pub divider_dp: f32,
    pub bar_blur_enabled: bool,
    pub center_title: bool,
    pub ios_input_field: bool,
    pub one_ui_switches: bool,
    pub disable_dividers: bool,
    pub glare_effects_type: i32,
    pub canvas_argb: u32,
    pub surface_argb: u32,
    pub card_argb: u32,
    pub text_primary_argb: u32,
    pub text_secondary_argb: u32,
    pub accent_argb: u32,
    pub bubble_out_argb: u32,
    pub bubble_in_argb: u32,
    pub action_bar_argb: u32,
    pub divider_argb: u32,
    pub badge_text_argb: u32,
    pub wallpaper_top_argb: u32,
    pub wallpaper_bottom_argb: u32,
    pub input_bg_argb: u32,
    pub selector_argb: u32,
    pub tab_active_argb: u32,
    pub tab_inactive_argb: u32,
}

/// WCAG relative luminance of an opaque sRGB color, shared by native themes and iOS import.
pub fn relative_luminance(argb: u32) -> f32 {
    let linear = |channel: u8| {
        let v = channel as f32 / 255.0;
        if v <= 0.04045 {
            v / 12.92
        } else {
            ((v + 0.055) / 1.055).powf(2.4)
        }
    };
    let r = linear((argb >> 16) as u8);
    let g = linear((argb >> 8) as u8);
    let b = linear(argb as u8);
    0.2126 * r + 0.7152 * g + 0.0722 * b
}

pub fn lerp_argb(a: u32, b: u32, t: f32) -> u32 {
    let t = t.clamp(0.0, 1.0);
    let mix = |shift: u32| -> u32 {
        let va = ((a >> shift) & 0xFF) as f32;
        let vb = ((b >> shift) & 0xFF) as f32;
        ((va + (vb - va) * t).round() as u32) & 0xFF
    };
    (mix(24) << 24) | (mix(16) << 16) | (mix(8) << 8) | mix(0)
}

pub fn all_theme_presets() -> Vec<RustThemePreset> {
    vec![
        RustThemePreset {
            id: "oled_black".to_string(),
            name: "OLED Black".to_string(),
            dark: true,
            canvas_argb: 0xFF00_0000,
            surface_argb: 0xFF00_0000,
            card_argb: 0xFF12_1215,
            text_primary_argb: 0xFFFF_FFFF,
            text_secondary_argb: 0xFFA2_A2AA,
            accent_argb: 0xFFF4_8444,
            bubble_out_argb: 0xFF9C_3E10,
            bubble_in_argb: 0xFF1E_1E25,
            action_bar_argb: 0xFF00_0000,
            divider_argb: 0xFF26_262B,
        },
        RustThemePreset {
            id: "tokyo_night".to_string(),
            name: "Tokyo Night".to_string(),
            dark: true,
            canvas_argb: 0xFF16_161E,
            surface_argb: 0xFF1A_1B26,
            card_argb: 0xFF24_283B,
            text_primary_argb: 0xFFC0_CAF5,
            text_secondary_argb: 0xFF9A_A5CE,
            accent_argb: 0xFF7A_A2F7,
            bubble_out_argb: 0xFF34_4E8E,
            bubble_in_argb: 0xFF29_2E42,
            action_bar_argb: 0xFF1A_1B26,
            divider_argb: 0xFF3B_4261,
        },
        RustThemePreset {
            id: "catppuccin_mocha".to_string(),
            name: "Catppuccin Mocha".to_string(),
            dark: true,
            canvas_argb: 0xFF11_111B,
            surface_argb: 0xFF18_1825,
            card_argb: 0xFF22_2236,
            text_primary_argb: 0xFFCD_D6F4,
            text_secondary_argb: 0xFFA6_ADC8,
            accent_argb: 0xFFCB_A6F7,
            bubble_out_argb: 0xFF63_468F,
            bubble_in_argb: 0xFF31_3244,
            action_bar_argb: 0xFF18_1825,
            divider_argb: 0xFF45_475A,
        },
        RustThemePreset {
            id: "dracula".to_string(),
            name: "Dracula".to_string(),
            dark: true,
            canvas_argb: 0xFF21_222C,
            surface_argb: 0xFF28_2A36,
            card_argb: 0xFF34_3746,
            text_primary_argb: 0xFFF8_F8F2,
            text_secondary_argb: 0xFFA8_B4DC,
            accent_argb: 0xFFBD_93F9,
            bubble_out_argb: 0xFF62_4594,
            bubble_in_argb: 0xFF44_475A,
            action_bar_argb: 0xFF28_2A36,
            divider_argb: 0xFF56_5A70,
        },
        RustThemePreset {
            id: "nord".to_string(),
            name: "Nord".to_string(),
            dark: true,
            canvas_argb: 0xFF27_2C36,
            surface_argb: 0xFF2E_3440,
            card_argb: 0xFF3B_4252,
            text_primary_argb: 0xFFEC_EFF4,
            text_secondary_argb: 0xFFD8_DEE9,
            accent_argb: 0xFF88_C0D0,
            bubble_out_argb: 0xFF4C_6B94,
            bubble_in_argb: 0xFF43_4C5E,
            action_bar_argb: 0xFF2E_3440,
            divider_argb: 0xFF55_6076,
        },
        RustThemePreset {
            id: "gruvbox_dark".to_string(),
            name: "Gruvbox Dark".to_string(),
            dark: true,
            canvas_argb: 0xFF1D_2021,
            surface_argb: 0xFF28_2828,
            card_argb: 0xFF3C_3836,
            text_primary_argb: 0xFFEB_DBB2,
            text_secondary_argb: 0xFFBD_AE93,
            accent_argb: 0xFFFE_8019,
            bubble_out_argb: 0xFF9D_4208,
            bubble_in_argb: 0xFF3C_3836,
            action_bar_argb: 0xFF28_2828,
            divider_argb: 0xFF50_4945,
        },
        RustThemePreset {
            id: "kanagawa_wave".to_string(),
            name: "Kanagawa Wave".to_string(),
            dark: true,
            canvas_argb: 0xFF16_161D,
            surface_argb: 0xFF1F_1F28,
            card_argb: 0xFF2A_2A37,
            text_primary_argb: 0xFFDC_D7BA,
            text_secondary_argb: 0xFFA6_A394,
            accent_argb: 0xFF7E_9CD8,
            bubble_out_argb: 0xFF2D_4F67,
            bubble_in_argb: 0xFF36_3646,
            action_bar_argb: 0xFF1F_1F28,
            divider_argb: 0xFF47_475B,
        },
        RustThemePreset {
            id: "rose_pine".to_string(),
            name: "Rosé Pine".to_string(),
            dark: true,
            canvas_argb: 0xFF19_1724,
            surface_argb: 0xFF1F_1D2E,
            card_argb: 0xFF26_233A,
            text_primary_argb: 0xFFE0_DEF4,
            text_secondary_argb: 0xFFA3_9FBD,
            accent_argb: 0xFFEB_BCBA,
            bubble_out_argb: 0xFF7A_4E62,
            bubble_in_argb: 0xFF2E_2A45,
            action_bar_argb: 0xFF1F_1D2E,
            divider_argb: 0xFF40_3D52,
        },
        RustThemePreset {
            id: "monochrome_minimal".to_string(),
            name: "Monochrome Minimal".to_string(),
            dark: true,
            canvas_argb: 0xFF00_0000,
            surface_argb: 0xFF0E_0E10,
            card_argb: 0xFF18_181B,
            text_primary_argb: 0xFFFF_FFFF,
            text_secondary_argb: 0xFFA4_A4AA,
            accent_argb: 0xFFFF_453A,
            bubble_out_argb: 0xFF3A_3A3E,
            bubble_in_argb: 0xFF1A_1A1D,
            action_bar_argb: 0xFF0C_0C0D,
            divider_argb: 0xFF2E_2E32,
        },
        RustThemePreset {
            id: "paper_white".to_string(),
            name: "Paper White (Light)".to_string(),
            dark: false,
            canvas_argb: 0xFFE9_EBF0,
            surface_argb: 0xFFFF_FFFF,
            card_argb: 0xFFF7_F8FB,
            text_primary_argb: 0xFF1C_1C1E,
            text_secondary_argb: 0xFF55_555C,
            accent_argb: 0xFF00_64D2,
            bubble_out_argb: 0xFFCC_E4FF,
            bubble_in_argb: 0xFFFF_FFFF,
            action_bar_argb: 0xFFF9_F9FB,
            divider_argb: 0xFFD2_D5DC,
        },
        RustThemePreset {
            id: "catppuccin_latte".to_string(),
            name: "Catppuccin Latte (Light)".to_string(),
            dark: false,
            canvas_argb: 0xFFDCE0E8,
            surface_argb: 0xFFEF_F1F5,
            card_argb: 0xFFFF_FFFF,
            text_primary_argb: 0xFF3E_4159,
            text_secondary_argb: 0xFF4F_526A,
            accent_argb: 0xFFB8_4A0E,
            bubble_out_argb: 0xFFF9_D5BA,
            bubble_in_argb: 0xFFFF_FFFF,
            action_bar_argb: 0xFFE6_E9EF,
            divider_argb: 0xFFC5_C9D4,
        },
        RustThemePreset {
            id: "solarized_light".to_string(),
            name: "Solarized Light".to_string(),
            dark: false,
            canvas_argb: 0xFFE5_DEC7,
            surface_argb: 0xFFF7_F0DC,
            card_argb: 0xFFFF_FBF0,
            text_primary_argb: 0xFF2B_3D42,
            text_secondary_argb: 0xFF46_5B62,
            accent_argb: 0xFF18_669E,
            bubble_out_argb: 0xFFC7_E3F7,
            bubble_in_argb: 0xFFFF_FBF2,
            action_bar_argb: 0xFFE8_E1CC,
            divider_argb: 0xFFC9_C1A8,
        },
        RustThemePreset {
            id: "github_light".to_string(),
            name: "GitHub Light".to_string(),
            dark: false,
            canvas_argb: 0xFFE6_EBF0,
            surface_argb: 0xFFFF_FFFF,
            card_argb: 0xFFF6_F8FA,
            text_primary_argb: 0xFF1F_2328,
            text_secondary_argb: 0xFF50_5963,
            accent_argb: 0xFF09_69DA,
            bubble_out_argb: 0xFFCC_E3FF,
            bubble_in_argb: 0xFFFF_FFFF,
            action_bar_argb: 0xFFF6_F8FA,
            divider_argb: 0xFFCA_D1D9,
        },
        RustThemePreset {
            id: "nord_snow".to_string(),
            name: "Nord Snow (Light)".to_string(),
            dark: false,
            canvas_argb: 0xFFDDE3EC,
            surface_argb: 0xFFF5_F7FA,
            card_argb: 0xFFFF_FFFF,
            text_primary_argb: 0xFF2E_3440,
            text_secondary_argb: 0xFF43_4C5E,
            accent_argb: 0xFF3E_628A,
            bubble_out_argb: 0xFFC9_DCED,
            bubble_in_argb: 0xFFFF_FFFF,
            action_bar_argb: 0xFFE5_E9F0,
            divider_argb: 0xFFC2_CAD8,
        },
    ]
}

pub fn find_theme_preset(id: &str) -> Option<RustThemePreset> {
    cached_theme_presets().iter().find(|p| p.id == id).cloned()
}

fn cached_theme_presets() -> &'static [RustThemePreset] {
    static PRESETS: std::sync::OnceLock<Vec<RustThemePreset>> = std::sync::OnceLock::new();
    PRESETS.get_or_init(all_theme_presets)
}

fn default_preset_for_polarity(dark: bool) -> RustThemePreset {
    if dark {
        RustThemePreset {
            id: "oled_black".to_string(),
            name: "OLED Black".to_string(),
            dark: true,
            canvas_argb: 0xFF00_0000,
            surface_argb: 0xFF00_0000,
            card_argb: 0xFF12_1215,
            text_primary_argb: 0xFFFF_FFFF,
            text_secondary_argb: 0xFF9A_9AA0,
            accent_argb: 0xFFF4_8444,
            bubble_out_argb: 0xFF9C_3E10,
            bubble_in_argb: 0xFF1E_1E23,
            action_bar_argb: 0xFF00_0000,
            divider_argb: 0xFF26_262B,
        }
    } else {
        RustThemePreset {
            id: "github_light".to_string(),
            name: "GitHub Light".to_string(),
            dark: false,
            canvas_argb: 0xFFF0_F3F6,
            surface_argb: 0xFFFF_FFFF,
            card_argb: 0xFFFF_FFFF,
            text_primary_argb: 0xFF1F_2328,
            text_secondary_argb: 0xFF57_606A,
            accent_argb: 0xFF09_69DA,
            bubble_out_argb: 0xFFDD_EEFF,
            bubble_in_argb: 0xFFFF_FFFF,
            action_bar_argb: 0xFFF6_F8FA,
            divider_argb: 0xFFD0_D7DE,
        }
    }
}

pub fn compile_style_sheet(
    style_id: u8,
    dark: bool,
    preset_id: &str,
    custom_accent_argb: u32,
) -> RustThemeStyleSheet {
    let base_preset = if preset_id.is_empty() || preset_id == "rust_auto" {
        default_preset_for_polarity(dark)
    } else {
        find_theme_preset(preset_id).unwrap_or_else(|| default_preset_for_polarity(dark))
    };

    let accent = if custom_accent_argb != 0 {
        custom_accent_argb
    } else {
        base_preset.accent_argb
    };

    let (
        card_radius_dp,
        bubble_radius_dp,
        divider_dp,
        bar_blur_enabled,
        center_title,
        ios_input_field,
        one_ui_switches,
        disable_dividers,
        glare_effects_type,
    ) = match style_id {
        1 => (18.0, 18.0, 0.0, false, false, false, true, true, 0),
        2 => (16.0, 19.0, 0.5, true, true, true, false, false, 1),
        // Material uses the same title and composer defaults as the native layout.
        // Android resolves the user's saved overrides for both styles.
        3 => (24.0, 20.0, 1.0, false, true, true, false, false, 0),
        _ => (12.0, 17.0, 0.5, false, true, true, true, true, 1),
    };

    // Keep the original graphite ink on light backgrounds when readable. In the
    // narrow middle range only pure black meets 4.5:1 against the accent.
    let badge_luminance = relative_luminance(accent) + 0.05;
    let badge_text_argb = if badge_luminance * badge_luminance < 1.05 * 0.05 {
        0xFFFF_FFFF
    } else if badge_luminance >= 4.5 * (relative_luminance(0xFF11_1111) + 0.05) {
        0xFF11_1111
    } else {
        0xFF00_0000
    };

    let (
        styled_canvas,
        styled_surface,
        styled_card,
        styled_action_bar,
        styled_divider,
        input_bg_argb,
        selector_argb,
        wallpaper_top_argb,
        wallpaper_bottom_argb,
    ) = match style_id {
        1 => {
            let canvas = if base_preset.dark {
                lerp_argb(base_preset.canvas_argb, 0xFF00_0000, 0.25)
            } else {
                lerp_argb(base_preset.canvas_argb, 0xFFE9_EEF5, 0.55)
            };
            let surface = base_preset.surface_argb;
            let card = if base_preset.dark {
                lerp_argb(base_preset.card_argb, 0xFFFF_FFFF, 0.04)
            } else {
                0xFFFF_FFFF
            };
            let action_bar = surface;
            let divider = if base_preset.dark {
                0x14FF_FFFF
            } else {
                0x1200_0000
            };
            let input_bg = if base_preset.dark {
                lerp_argb(surface, 0xFFFF_FFFF, 0.08)
            } else {
                lerp_argb(canvas, 0xFF00_0000, 0.04)
            };
            let selector = (accent & 0x00FF_FFFF) | 0x1A00_0000;
            let wp_top = lerp_argb(canvas, accent, 0.08);
            let wp_bot = lerp_argb(surface, accent, 0.14);
            (canvas, surface, card, action_bar, divider, input_bg, selector, wp_top, wp_bot)
        }
        2 => {
            let canvas = base_preset.canvas_argb;
            let surface = if base_preset.dark {
                if base_preset.id == "oled_black" || base_preset.id == "monochrome_minimal" {
                    base_preset.surface_argb
                } else {
                    lerp_argb(base_preset.surface_argb, 0xFF12_1622, 0.18)
                }
            } else {
                lerp_argb(base_preset.surface_argb, 0xFFFF_FFFF, 0.65)
            };
            let card = base_preset.card_argb;
            let action_bar = if base_preset.dark {
                if base_preset.id == "oled_black" {
                    0xF000_0000
                } else {
                    (lerp_argb(surface, accent, 0.06) & 0x00FF_FFFF) | 0xF000_0000
                }
            } else {
                (lerp_argb(surface, accent, 0.05) & 0x00FF_FFFF) | 0xF400_0000
            };
            let divider = if base_preset.dark {
                0x22FF_FFFF
            } else {
                0x1C00_0000
            };
            let input_bg = if base_preset.dark {
                0x24FF_FFFF
            } else {
                0x1200_0000
            };
            let selector = (accent & 0x00FF_FFFF) | 0x2000_0000;
            let wp_top = lerp_argb(canvas, accent, 0.16);
            let wp_bot = lerp_argb(surface, accent, 0.24);
            (canvas, surface, card, action_bar, divider, input_bg, selector, wp_top, wp_bot)
        }
        _ => {
            let canvas = base_preset.canvas_argb;
            let surface = base_preset.surface_argb;
            let card = base_preset.card_argb;
            let action_bar = base_preset.action_bar_argb;
            let divider = base_preset.divider_argb;
            let input_bg = if base_preset.dark {
                lerp_argb(surface, 0xFFFF_FFFF, 0.07)
            } else {
                lerp_argb(canvas, 0xFF00_0000, 0.03)
            };
            let selector = (accent & 0x00FF_FFFF) | 0x1800_0000;
            let wp_top = lerp_argb(canvas, accent, 0.12);
            let wp_bot = lerp_argb(surface, accent, 0.18);
            (canvas, surface, card, action_bar, divider, input_bg, selector, wp_top, wp_bot)
        }
    };

    RustThemeStyleSheet {
        style_id,
        dark: base_preset.dark,
        card_radius_dp,
        bubble_radius_dp,
        divider_dp,
        bar_blur_enabled,
        center_title,
        ios_input_field,
        one_ui_switches,
        disable_dividers,
        glare_effects_type,
        canvas_argb: styled_canvas,
        surface_argb: styled_surface,
        card_argb: styled_card,
        text_primary_argb: base_preset.text_primary_argb,
        text_secondary_argb: base_preset.text_secondary_argb,
        accent_argb: accent,
        bubble_out_argb: if custom_accent_argb != 0 {
            if base_preset.dark {
                lerp_argb(accent, 0xFF00_0000, 0.25)
            } else {
                lerp_argb(accent, 0xFFFF_FFFF, 0.80)
            }
        } else {
            base_preset.bubble_out_argb
        },
        bubble_in_argb: base_preset.bubble_in_argb,
        action_bar_argb: styled_action_bar,
        divider_argb: styled_divider,
        badge_text_argb,
        wallpaper_top_argb,
        wallpaper_bottom_argb,
        input_bg_argb,
        selector_argb,
        tab_active_argb: accent,
        tab_inactive_argb: base_preset.text_secondary_argb,
    }
}

#[cfg(test)]
mod tests {
    use super::{all_theme_presets, compile_style_sheet, relative_luminance, RustThemeStyleSheet};

    #[test]
    fn unread_badge_text_stays_readable_on_presets_and_custom_accents() {
        let check = |sheet: RustThemeStyleSheet| {
            let ink = relative_luminance(sheet.badge_text_argb) + 0.05;
            let fill = relative_luminance(sheet.accent_argb) + 0.05;
            assert!(ink.max(fill) / ink.min(fill) >= 4.5, "{:08x}", sheet.accent_argb);
        };
        assert!((relative_luminance(0xFF80_8080) - 0.21586).abs() < 0.00001);
        let presets = all_theme_presets();
        assert_eq!(presets.len(), 14);
        for preset in presets {
            check(compile_style_sheet(2, preset.dark, &preset.id, 0));
        }
        for gray in 0..=255 {
            check(compile_style_sheet(2, false, "", 0xFF00_0000 | gray * 0x010101));
        }
    }

    #[test]
    fn theme_style_metrics_are_independent_of_palette() {
        for dark in [false, true] {
            let accent = 0xFF32_71AD;
            let miuix = compile_style_sheet(1, dark, "", accent);
            let ios = compile_style_sheet(2, dark, "", accent);
            let material = compile_style_sheet(3, dark, "", accent);
            assert_eq!((miuix.card_radius_dp, miuix.bubble_radius_dp), (18.0, 18.0));
            assert!(miuix.disable_dividers && miuix.one_ui_switches);
            assert_eq!((ios.card_radius_dp, ios.bubble_radius_dp), (16.0, 19.0));
            assert!(ios.bar_blur_enabled && ios.center_title && ios.ios_input_field);
            assert_eq!((material.card_radius_dp, material.bubble_radius_dp), (24.0, 20.0));
            assert_eq!(material.divider_dp, 1.0);
            assert!(!material.disable_dividers && !material.one_ui_switches);
            assert!(!miuix.center_title && !miuix.ios_input_field);
            assert_eq!(material.center_title, ios.center_title);
            assert_eq!(material.ios_input_field, ios.ios_input_field);
            for sheet in [miuix, material] {
                assert!(!sheet.bar_blur_enabled);
                assert_eq!(sheet.accent_argb, accent);
            }
        }
    }
}
