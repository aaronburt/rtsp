//! Stroke icons from the mockup, drawn as SVG and tinted per use.

use iced::widget::{Svg, svg};
use iced::{Color, Length};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Icon {
    Camera,
    Grid,
    Film,
    Clock,
    Radar,
    Gear,
    Plus,
    Star,
    Back,
    Edit,
    Trash,
    Volume,
    Mute,
    Snapshot,
    Record,
    Pip,
    Cast,
    Fullscreen,
    Up,
    Down,
    Left,
    Right,
    Eye,
    Refresh,
    Offline,
}

fn paths(icon: Icon) -> &'static str {
    match icon {
        Icon::Camera => r#"<path d="M15 10l5-3v10l-5-3"/><rect x="3" y="7" width="12" height="10" rx="2"/>"#,
        Icon::Grid => {
            r#"<rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/><rect x="14" y="14" width="7" height="7" rx="1"/>"#
        }
        Icon::Film => {
            r#"<rect x="3" y="4" width="18" height="16" rx="2"/><path d="M7 4v16M17 4v16M3 9h4M17 9h4M3 15h4M17 15h4"/>"#
        }
        Icon::Clock => r#"<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>"#,
        Icon::Radar => {
            r#"<circle cx="12" cy="12" r="2"/><path d="M16.2 7.8a6 6 0 010 8.4M7.8 16.2a6 6 0 010-8.4M19 5a10 10 0 010 14M5 19A10 10 0 015 5"/>"#
        }
        Icon::Gear => {
            r#"<circle cx="12" cy="12" r="3"/><path d="M12 2v3M12 19v3M2 12h3M19 12h3M4.9 4.9L7 7M17 17l2.1 2.1M4.9 19.1L7 17M17 7l2.1-2.1"/>"#
        }
        Icon::Plus => r#"<path d="M12 5v14M5 12h14"/>"#,
        Icon::Star => {
            r#"<path fill="white" d="M12 3l2.8 5.7 6.2.9-4.5 4.4 1 6.2L12 17.3l-5.5 2.9 1-6.2L3 9.6l6.2-.9z"/>"#
        }
        Icon::Back => r#"<path d="M15 5l-7 7 7 7"/>"#,
        Icon::Edit => r#"<path d="M4 20h4L19 9l-4-4L4 16z"/>"#,
        Icon::Trash => r#"<path d="M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13"/>"#,
        Icon::Volume => r#"<path d="M4 9h4l5-4v14l-5-4H4z"/><path d="M16 9a4 4 0 010 6M19 6a8 8 0 010 12"/>"#,
        Icon::Mute => r#"<path d="M4 9h4l5-4v14l-5-4H4z"/><path d="M17 9l5 6M22 9l-5 6"/>"#,
        Icon::Snapshot => r#"<path d="M4 8h3l2-3h6l2 3h3v11H4z"/><circle cx="12" cy="13" r="3.5"/>"#,
        Icon::Record => r#"<circle cx="12" cy="12" r="6" fill="white" stroke="none"/>"#,
        Icon::Pip => {
            r#"<rect x="3" y="5" width="18" height="14" rx="2"/><rect x="12" y="12" width="6" height="4" fill="white"/>"#
        }
        Icon::Cast => {
            r#"<path d="M3 18a3 3 0 013 3M3 14a7 7 0 017 7M3 10a11 11 0 0111 11"/><path d="M3 7V5h18v14h-5"/>"#
        }
        Icon::Fullscreen => r#"<path d="M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5"/>"#,
        Icon::Up => r#"<path d="M6 15l6-6 6 6"/>"#,
        Icon::Down => r#"<path d="M6 9l6 6 6-6"/>"#,
        Icon::Left => r#"<path d="M15 6l-6 6 6 6"/>"#,
        Icon::Right => r#"<path d="M9 6l6 6-6 6"/>"#,
        Icon::Eye => r#"<path d="M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12z"/><circle cx="12" cy="12" r="3"/>"#,
        Icon::Refresh => r#"<path d="M20 11a8 8 0 10-2.3 5.7M20 4v7h-7"/>"#,
        Icon::Offline => r#"<path d="M3 3l18 18M10 7h5v4M15 15v2H3V7h4"/>"#,
    }
}

/// Builds the icon at `size` px, tinted with `color`.
pub fn icon<'a>(icon: Icon, size: f32, color: Color) -> Svg<'a> {
    let doc = format!(
        r#"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="white" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">{}</svg>"#,
        paths(icon)
    );
    svg(svg::Handle::from_memory(doc.into_bytes()))
        .width(Length::Fixed(size))
        .height(Length::Fixed(size))
        .style(move |_, _| svg::Style { color: Some(color) })
}
