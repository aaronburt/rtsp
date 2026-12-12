// No console window in release builds.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod app;
mod crypto;
mod icons;
mod model;
mod store;
mod theme;
mod view;

fn main() -> iced::Result {
    iced::application(app::App::new, app::App::update, app::App::view)
        .title(app::App::title)
        .theme(theme::theme())
        .font(theme::INTER_TIGHT_BYTES)
        .font(theme::JETBRAINS_MONO_BYTES)
        .default_font(theme::BODY)
        .window_size((1440.0, 900.0))
        .centered()
        .run()
}
