//! Colours, fonts and widget styles shared with the Android app's dark theme.

use iced::border::Radius;
use iced::theme::Palette;
use iced::widget::{button, container, text_input};
use iced::{Background, Border, Color, Font, Theme, font};

const fn rgb(hex: u32) -> Color {
    Color::from_rgb8((hex >> 16) as u8, (hex >> 8) as u8, hex as u8)
}

pub const AMBER: Color = rgb(0xFFB224);
pub const AMBER_CONTAINER: Color = rgb(0x3A2E12);
pub const AMBER_BORDER: Color = rgb(0x5A461A);
pub const ON_AMBER: Color = rgb(0x1A1305);
pub const DANGER: Color = rgb(0xFF5D52);
pub const DANGER_CONTAINER: Color = rgb(0x3A2224);
pub const ON_DANGER_CONTAINER: Color = rgb(0xFFD3CF);
pub const OFFLINE_TEXT: Color = rgb(0xFF9A92);
pub const SUCCESS: Color = rgb(0x3DD68C);
pub const PENDING: Color = rgb(0xFF9500);

pub const INK: Color = rgb(0x0E1012);
pub const RAIL: Color = rgb(0x121518);
pub const RAISED: Color = rgb(0x16191C);
pub const RAISED_HIGH: Color = rgb(0x1D2125);
pub const RAISED_HIGHEST: Color = rgb(0x2A2F35);
pub const OUTLINE: Color = rgb(0x2E343A);
pub const DIVIDER: Color = rgb(0x23282D);
pub const ON_INK: Color = rgb(0xECEEF0);
pub const MUTED: Color = rgb(0xA1A8B0);
pub const SUBTLE: Color = rgb(0xC9CED3);

pub const INTER_TIGHT_BYTES: &[u8] = include_bytes!("../../app/src/main/res/font/inter_tight.ttf");
pub const JETBRAINS_MONO_BYTES: &[u8] = include_bytes!("../../app/src/main/res/font/jetbrains_mono.ttf");

pub const BODY: Font = Font::with_name("Inter Tight");
pub const SEMIBOLD: Font = Font {
    weight: font::Weight::Semibold,
    ..BODY
};
pub const BOLD: Font = Font {
    weight: font::Weight::Bold,
    ..BODY
};
pub const MONO: Font = Font::with_name("JetBrains Mono");

pub fn theme() -> Theme {
    Theme::custom(
        "RTSP Dark",
        Palette {
            background: INK,
            text: ON_INK,
            primary: AMBER,
            success: SUCCESS,
            warning: PENDING,
            danger: DANGER,
        },
    )
}

fn border(color: Color, width: f32, radius: impl Into<Radius>) -> Border {
    Border {
        color,
        width,
        radius: radius.into(),
    }
}

// ---------- containers ----------

pub fn rail(_: &Theme) -> container::Style {
    container::Style {
        background: Some(RAIL.into()),
        ..Default::default()
    }
}

pub fn card(_: &Theme) -> container::Style {
    container::Style {
        background: Some(RAISED.into()),
        border: border(DIVIDER, 1.0, 14.0),
        text_color: Some(ON_INK),
        ..Default::default()
    }
}

pub fn video_placeholder(_: &Theme) -> container::Style {
    container::Style {
        background: Some(Background::Color(rgb(0x1B2228))),
        ..Default::default()
    }
}

pub fn offline_video(_: &Theme) -> container::Style {
    container::Style {
        background: Some(rgb(0x241617).into()),
        text_color: Some(OFFLINE_TEXT),
        ..Default::default()
    }
}

pub fn overlay_badge(_: &Theme) -> container::Style {
    container::Style {
        background: Some(Color { a: 0.6, ..Color::BLACK }.into()),
        border: border(Color::TRANSPARENT, 0.0, 5.0),
        text_color: Some(ON_INK),
        ..Default::default()
    }
}

pub fn status_ok(_: &Theme) -> container::Style {
    container::Style {
        background: Some(rgb(0x123024).into()),
        border: border(Color::TRANSPARENT, 0.0, 10.0),
        text_color: Some(SUCCESS),
        ..Default::default()
    }
}

pub fn status_error(_: &Theme) -> container::Style {
    container::Style {
        background: Some(DANGER_CONTAINER.into()),
        border: border(Color::TRANSPARENT, 0.0, 10.0),
        text_color: Some(ON_DANGER_CONTAINER),
        ..Default::default()
    }
}

pub fn dot(color: Color) -> impl Fn(&Theme) -> container::Style {
    move |_| container::Style {
        background: Some(color.into()),
        border: border(Color::TRANSPARENT, 0.0, 99.0),
        ..Default::default()
    }
}

// ---------- buttons ----------

pub fn primary(_: &Theme, status: button::Status) -> button::Style {
    let bg = match status {
        button::Status::Hovered => rgb(0xFFC75A),
        button::Status::Pressed => rgb(0xE89E14),
        button::Status::Disabled => RAISED_HIGHEST,
        button::Status::Active => AMBER,
    };
    button::Style {
        background: Some(bg.into()),
        text_color: if status == button::Status::Disabled {
            MUTED
        } else {
            ON_AMBER
        },
        border: border(bg, 1.0, 999.0),
        ..Default::default()
    }
}

pub fn secondary(_: &Theme, status: button::Status) -> button::Style {
    let bg = match status {
        button::Status::Hovered | button::Status::Pressed => RAISED_HIGH,
        _ => RAISED,
    };
    button::Style {
        background: Some(bg.into()),
        text_color: if status == button::Status::Disabled {
            MUTED
        } else {
            ON_INK
        },
        border: border(OUTLINE, 1.0, 999.0),
        ..Default::default()
    }
}

pub fn danger(_: &Theme, status: button::Status) -> button::Style {
    button::Style {
        background: Some(DANGER_CONTAINER.into()),
        text_color: ON_DANGER_CONTAINER,
        border: border(
            if status == button::Status::Hovered {
                DANGER
            } else {
                rgb(0x5A3033)
            },
            1.0,
            999.0,
        ),
        ..Default::default()
    }
}

/// A chip or segment: amber when selected, outlined otherwise.
pub fn chip(selected: bool) -> impl Fn(&Theme, button::Status) -> button::Style {
    move |_, status| {
        if selected {
            button::Style {
                background: Some(AMBER_CONTAINER.into()),
                text_color: AMBER,
                border: border(AMBER_BORDER, 1.0, 999.0),
                ..Default::default()
            }
        } else {
            button::Style {
                background: Some(
                    if status == button::Status::Hovered {
                        RAISED_HIGH
                    } else {
                        Color::TRANSPARENT
                    }
                    .into(),
                ),
                text_color: SUBTLE,
                border: border(OUTLINE, 1.0, 999.0),
                ..Default::default()
            }
        }
    }
}

/// A segment inside a segmented control.
pub fn segment(selected: bool) -> impl Fn(&Theme, button::Status) -> button::Style {
    move |_, status| button::Style {
        background: Some(
            if selected {
                AMBER_CONTAINER
            } else if status == button::Status::Hovered {
                RAISED_HIGH
            } else {
                Color::TRANSPARENT
            }
            .into(),
        ),
        text_color: if selected { AMBER } else { MUTED },
        border: border(Color::TRANSPARENT, 0.0, 8.0),
        ..Default::default()
    }
}

pub fn segmented_group(_: &Theme) -> container::Style {
    container::Style {
        background: Some(RAISED.into()),
        border: border(OUTLINE, 1.0, 11.0),
        ..Default::default()
    }
}

/// A sidebar destination.
pub fn nav(selected: bool) -> impl Fn(&Theme, button::Status) -> button::Style {
    move |_, status| {
        if selected {
            button::Style {
                background: Some(AMBER_CONTAINER.into()),
                text_color: AMBER,
                border: border(AMBER_BORDER, 1.0, 10.0),
                ..Default::default()
            }
        } else {
            button::Style {
                background: Some(
                    if status == button::Status::Hovered {
                        RAISED_HIGH
                    } else {
                        Color::TRANSPARENT
                    }
                    .into(),
                ),
                text_color: SUBTLE,
                border: border(Color::TRANSPARENT, 1.0, 10.0),
                ..Default::default()
            }
        }
    }
}

/// A camera tile: the whole card is clickable.
pub fn tile(_: &Theme, status: button::Status) -> button::Style {
    button::Style {
        background: Some(RAISED.into()),
        text_color: ON_INK,
        border: border(
            if status == button::Status::Hovered {
                OUTLINE
            } else {
                DIVIDER
            },
            1.0,
            14.0,
        ),
        ..Default::default()
    }
}

pub fn icon_button(_: &Theme, status: button::Status) -> button::Style {
    button::Style {
        background: Some(
            if status == button::Status::Hovered {
                RAISED_HIGH
            } else {
                RAISED
            }
            .into(),
        ),
        text_color: ON_INK,
        border: border(OUTLINE, 1.0, 10.0),
        ..Default::default()
    }
}

pub fn ghost(_: &Theme, status: button::Status) -> button::Style {
    button::Style {
        background: Some(
            if status == button::Status::Hovered {
                RAISED_HIGH
            } else {
                Color::TRANSPARENT
            }
            .into(),
        ),
        text_color: MUTED,
        border: border(Color::TRANSPARENT, 0.0, 8.0),
        ..Default::default()
    }
}

// ---------- inputs ----------

pub fn input(_: &Theme, status: text_input::Status) -> text_input::Style {
    let focused = matches!(status, text_input::Status::Focused { .. });
    text_input::Style {
        background: RAISED.into(),
        border: border(if focused { AMBER } else { OUTLINE }, 1.0, 10.0),
        icon: MUTED,
        placeholder: rgb(0x6B727A),
        value: ON_INK,
        selection: Color { a: 0.35, ..AMBER },
    }
}
