//! Screens, laid out after the Windows mockup.

use iced::widget::{
    Column, Row, button, column, container, row, scrollable, slider, space, stack, text, text_input, toggler,
};
use iced::{Alignment, Color, Element, Length, Padding};

use crate::app::{App, FormField, Layout, Message, Screen, SettingToggle};
use crate::icons::{Icon, icon};
use crate::model::{Camera, Filter, Transport};
use crate::theme::{self as t};

type El<'a> = Element<'a, Message>;

impl App {
    pub fn view(&self) -> El<'_> {
        let page: El<'_> = match self.screen {
            Screen::Cameras => self.cameras_view(),
            Screen::Live(id) => match self.camera(id) {
                Some(c) => self.live_view(c),
                None => empty("This camera no longer exists.", None),
            },
            Screen::Multiview => self.multiview_view(),
            Screen::Recordings => empty(
                "Recordings and snapshots will appear here.",
                Some("Record or snapshot from live view to fill this list."),
            ),
            Screen::Playback => empty(
                "DVR playback",
                Some("Browse and download recordings from an XMEye / DVR-IP recorder. Coming in a later step."),
            ),
            Screen::Form(id) => self.form_view(id),
            Screen::Settings => self.settings_view(),
        };

        let mut main = column![].height(Length::Fill);
        if let Some(err) = &self.error {
            main = main.push(
                container(text(err.clone()).size(13))
                    .padding([10, 16])
                    .width(Length::Fill)
                    .style(t::status_error),
            );
        }
        main = main.push(page);

        row![self.sidebar(), container(main).width(Length::Fill).height(Length::Fill)]
            .height(Length::Fill)
            .into()
    }

    fn sidebar(&self) -> El<'_> {
        let current = match self.screen {
            Screen::Cameras | Screen::Live(_) => 0,
            Screen::Multiview => 1,
            Screen::Recordings => 2,
            Screen::Playback => 3,
            Screen::Form(_) => 4,
            Screen::Settings => 5,
        };
        let items = [
            (Icon::Camera, "Cameras", Screen::Cameras),
            (Icon::Grid, "Multiview", Screen::Multiview),
            (Icon::Film, "Recordings", Screen::Recordings),
            (Icon::Clock, "DVR playback", Screen::Playback),
            (Icon::Radar, "Discover", Screen::Form(None)),
            (Icon::Gear, "Settings", Screen::Settings),
        ];
        let mut nav = column![].spacing(4);
        for (i, (ic, label, screen)) in items.into_iter().enumerate() {
            let selected = i == current;
            let color = if selected { t::AMBER } else { t::SUBTLE };
            nav = nav.push(
                button(
                    row![icon(ic, 18.0, color), text(label).size(14)]
                        .spacing(12)
                        .align_y(Alignment::Center),
                )
                .on_press(Message::Navigate(screen))
                .width(Length::Fill)
                .padding([10, 12])
                .style(t::nav(selected)),
            );
        }

        let mut quick = column![
            text("QUICK OPEN")
                .font(t::MONO)
                .size(10)
                .color(Color::from_rgb8(0x8A, 0x91, 0x99))
        ]
        .spacing(2)
        .padding(Padding::new(0.0).top(18.0).left(12.0));
        for c in self.ordered().into_iter().take(8) {
            let dot = if self.offline.contains(&c.id) {
                t::DANGER
            } else {
                t::SUCCESS
            };
            quick = quick.push(
                button(
                    row![status_dot(dot, 7.0), text(c.name.clone()).size(13)]
                        .spacing(10)
                        .align_y(Alignment::Center),
                )
                .on_press(Message::Navigate(Screen::Live(c.id)))
                .width(Length::Fill)
                .padding([6, 0])
                .style(t::nav(false)),
            );
        }

        container(column![nav, quick].spacing(4))
            .width(232)
            .height(Length::Fill)
            .padding([14, 10])
            .style(t::rail)
            .into()
    }

    // ---------- Cameras ----------

    fn cameras_view(&self) -> El<'_> {
        let online = self.cameras.len() - self.offline.len().min(self.cameras.len());
        let header = row![
            column![
                text("Cameras").font(t::BOLD).size(30),
                text(format!("{} cameras · {} online", self.cameras.len(), online))
                    .font(t::MONO)
                    .size(12)
                    .color(t::MUTED),
            ]
            .spacing(4)
            .width(Length::Fill),
            text_input("Search cameras", &self.search)
                .on_input(Message::Search)
                .padding(10)
                .width(280)
                .style(t::input),
            primary_button(Icon::Plus, "Add camera", Some(Message::Navigate(Screen::Form(None)))),
        ]
        .spacing(16)
        .align_y(Alignment::End);

        let favs = self.cameras.iter().filter(|c| c.favourite).count();
        let chips = row![
            chip(
                format!("All {}", self.cameras.len()),
                self.filter == Filter::All,
                Message::Filter(Filter::All)
            ),
            chip(
                format!("Offline {}", self.offline.len()),
                self.filter == Filter::Offline,
                Message::Filter(Filter::Offline)
            ),
            chip(
                format!("Favourites {favs}"),
                self.filter == Filter::Favourites,
                Message::Filter(Filter::Favourites)
            ),
        ]
        .spacing(8);

        let visible = self.visible();
        let body: El<'_> = if self.cameras.is_empty() {
            empty(
                "No cameras yet",
                Some("Add an rtsp:// camera, or scan your network for ONVIF cameras and DVRs."),
            )
        } else if visible.is_empty() {
            empty("No cameras match.", None)
        } else {
            let tiles = Row::with_children(visible.into_iter().map(|c| self.camera_tile(c)))
                .spacing(18)
                .wrap()
                .vertical_spacing(18);
            scrollable(container(tiles).padding(Padding::new(0.0).bottom(32.0)))
                .height(Length::Fill)
                .into()
        };

        column![header, chips, body].spacing(18).padding([28, 32]).into()
    }

    fn camera_tile<'a>(&'a self, c: &'a Camera) -> El<'a> {
        let offline = self.offline.contains(&c.id);
        let video: El<'a> = if offline {
            container(
                column![icon(Icon::Offline, 26.0, t::OFFLINE_TEXT), text("Offline").size(13)]
                    .spacing(8)
                    .align_x(Alignment::Center),
            )
            .center(Length::Fill)
            .style(t::offline_video)
            .into()
        } else {
            container(icon(Icon::Camera, 28.0, t::OUTLINE))
                .center(Length::Fill)
                .style(t::video_placeholder)
                .into()
        };
        let video = container(video).width(Length::Fill).height(169);

        let star = button(icon(
            Icon::Star,
            16.0,
            if c.favourite { t::AMBER } else { t::RAISED_HIGHEST },
        ))
        .on_press(Message::ToggleFavourite(c.id))
        .padding(4)
        .style(t::ghost);

        let info = row![
            status_dot(if offline { t::DANGER } else { t::SUCCESS }, 8.0),
            column![
                text(c.name.clone()).font(t::SEMIBOLD).size(15),
                text(c.host()).font(t::MONO).size(11).color(t::MUTED),
            ]
            .width(Length::Fill),
            star,
        ]
        .spacing(10)
        .align_y(Alignment::Center)
        .padding([12, 14]);

        button(column![video, info])
            .on_press(Message::Navigate(Screen::Live(c.id)))
            .padding(0)
            .width(300)
            .style(t::tile)
            .into()
    }

    // ---------- Live ----------

    fn live_view<'a>(&'a self, c: &'a Camera) -> El<'a> {
        let header = row![
            icon_button(Icon::Back, Message::Navigate(Screen::Cameras)),
            column![
                row![
                    text(c.name.clone()).font(t::BOLD).size(20),
                    badge("● LIVE", t::status_ok)
                ]
                .spacing(10)
                .align_y(Alignment::Center),
                text(format!(
                    "{} · {} · {}",
                    c.active_url(),
                    if c.is_remote() { "Remote" } else { "Home" },
                    c.transport.label()
                ))
                .font(t::MONO)
                .size(11)
                .color(t::MUTED),
            ]
            .width(Length::Fill),
            segmented([
                ("Main", !self.use_sub, Message::UseSubStream(false)),
                ("Sub", self.use_sub, Message::UseSubStream(true))
            ]),
            icon_button(Icon::Edit, Message::Navigate(Screen::Form(Some(c.id)))),
        ]
        .spacing(14)
        .align_y(Alignment::Center)
        .padding([16, 24]);

        let ctrl = |ic: Icon, msg: Message, active: bool| {
            button(icon(ic, 18.0, if active { t::AMBER } else { t::ON_INK }))
                .on_press(msg)
                .padding(11)
                .style(move |th: &iced::Theme, st| {
                    if active {
                        t::chip(true)(th, st)
                    } else {
                        t::icon_button(th, st)
                    }
                })
        };
        let controls = container(
            row![
                ctrl(
                    if self.muted { Icon::Mute } else { Icon::Volume },
                    Message::ToggleMute,
                    false
                ),
                ctrl(Icon::Snapshot, Message::ToggleMute, false),
                ctrl(Icon::Record, Message::ToggleMute, false),
                ctrl(Icon::Pip, Message::ToggleMute, false),
                ctrl(Icon::Cast, Message::ToggleCastMenu, self.cast_menu_open),
                ctrl(Icon::Fullscreen, Message::ToggleMute, false),
            ]
            .spacing(6),
        )
        .padding(6)
        .style(t::card);

        let mut overlay = column![space::vertical()]
            .align_x(Alignment::Center)
            .width(Length::Fill)
            .padding(14);
        if self.cast_menu_open {
            overlay = overlay.push(cast_menu());
        }
        overlay = overlay.push(controls);

        let video = stack![
            container(
                column![
                    icon(Icon::Camera, 40.0, t::OUTLINE),
                    text("Video playback is wired up in the next step")
                        .size(13)
                        .color(t::MUTED)
                ]
                .spacing(10)
                .align_x(Alignment::Center)
            )
            .center(Length::Fill)
            .style(t::video_placeholder),
            overlay,
        ]
        .width(Length::Fill)
        .height(Length::Fill);

        let ptz_btn = |ic: Icon| button(icon(ic, 18.0, t::ON_INK)).padding(14).style(t::icon_button);
        let ptz = panel(
            "Pan, tilt, zoom",
            column![
                row![space::horizontal().width(48), ptz_btn(Icon::Up)].spacing(6),
                row![ptz_btn(Icon::Left), ptz_btn(Icon::Camera), ptz_btn(Icon::Right)].spacing(6),
                row![space::horizontal().width(48), ptz_btn(Icon::Down)].spacing(6),
                text("Hold to move · arrow keys work too")
                    .font(t::MONO)
                    .size(11)
                    .color(t::MUTED),
            ]
            .spacing(6)
            .into(),
        );
        let details = panel(
            "Stream details",
            column![
                kv("Stream", if self.use_sub { "Sub" } else { "Main" }),
                kv("Transport", c.transport.label()),
                kv("Latency", &format!("{} ms", c.latency_ms)),
                kv("Reconnect", if c.auto_reconnect { "On" } else { "Off" }),
            ]
            .spacing(6)
            .into(),
        );

        column![
            header,
            row![
                container(video).width(Length::FillPortion(3)).height(Length::Fill),
                column![ptz, details].spacing(14).width(320),
            ]
            .spacing(20)
            .padding([20, 24])
            .height(Length::Fill),
        ]
        .into()
    }

    // ---------- Multiview ----------

    fn multiview_view(&self) -> El<'_> {
        let layouts = segmented(Layout::ALL.map(|l| (l.label(), l == self.layout, Message::Layout(l))));
        let header = row![
            column![
                text("Multiview").font(t::BOLD).size(22),
                text(format!(
                    "page {} of {}",
                    self.multiview_page + 1,
                    self.multiview_pages()
                ))
                .font(t::MONO)
                .size(12)
                .color(t::MUTED),
            ]
            .width(Length::Fill),
            layouts,
            icon_button(Icon::Left, Message::MultiviewPage(-1)),
            icon_button(Icon::Right, Message::MultiviewPage(1)),
        ]
        .spacing(12)
        .align_y(Alignment::Center)
        .padding([16, 24]);

        let (cols, rows) = self.layout.shape();
        let ordered = self.ordered();
        let start = self.multiview_page * self.layout.capacity();
        let mut grid = Column::new().spacing(6).height(Length::Fill);
        for r in 0..rows {
            let mut line = Row::new().spacing(6).height(Length::Fill);
            for col in 0..cols {
                let tile: El<'_> = match ordered.get(start + r * cols + col) {
                    Some(c) => {
                        let label = container(
                            row![
                                status_dot(t::SUCCESS, 7.0),
                                text(c.name.clone()).font(t::SEMIBOLD).size(12)
                            ]
                            .spacing(6)
                            .align_y(Alignment::Center),
                        )
                        .padding([3, 8])
                        .style(t::overlay_badge);
                        button(stack![
                            container(icon(Icon::Camera, 24.0, t::OUTLINE))
                                .center(Length::Fill)
                                .style(t::video_placeholder),
                            container(label).padding(8),
                        ])
                        .on_press(Message::Navigate(Screen::Live(c.id)))
                        .padding(0)
                        .width(Length::Fill)
                        .height(Length::Fill)
                        .style(t::ghost)
                        .into()
                    }
                    None => container(space::horizontal())
                        .width(Length::Fill)
                        .height(Length::Fill)
                        .into(),
                };
                line = line.push(tile);
            }
            grid = grid.push(line);
        }

        column![
            header,
            container(grid)
                .padding(6)
                .style(|_| container::Style {
                    background: Some(Color::BLACK.into()),
                    ..Default::default()
                })
                .width(Length::Fill)
                .height(Length::Fill),
        ]
        .padding(Padding::new(0.0).bottom(16.0))
        .into()
    }

    // ---------- Add / edit camera ----------

    fn form_view(&self, editing: Option<u64>) -> El<'_> {
        let f = &self.form;
        let title = if editing.is_some() { "Edit camera" } else { "Add camera" };
        let field = |label: &'static str,
                     placeholder: &'static str,
                     value: &str,
                     on: fn(String) -> FormField,
                     hint: Option<&'static str>,
                     error: Option<&'static str>,
                     mono: bool| {
            let mut input = text_input(placeholder, value)
                .on_input(move |v| Message::Form(on(v)))
                .on_submit(Message::SaveForm)
                .padding(10)
                .style(t::input);
            if mono {
                input = input.font(t::MONO);
            }
            let mut col = column![text(label).font(t::SEMIBOLD).size(12).color(t::SUBTLE), input].spacing(6);
            if let Some(e) = error {
                col = col.push(text(e).size(12).color(t::DANGER));
            } else if let Some(h) = hint {
                col = col.push(text(h).size(12).color(t::MUTED));
            }
            col
        };

        let password = column![
            text("Password").font(t::SEMIBOLD).size(12).color(t::SUBTLE),
            row![
                text_input("Password", &f.password)
                    .on_input(|v| Message::Form(FormField::Password(v)))
                    .on_submit(Message::SaveForm)
                    .secure(!f.show_password)
                    .padding(10)
                    .style(t::input),
                button(icon(Icon::Eye, 18.0, if f.show_password { t::AMBER } else { t::MUTED }))
                    .on_press(Message::Form(FormField::ShowPassword(!f.show_password)))
                    .padding(10)
                    .style(t::icon_button),
            ]
            .spacing(6),
            text("Encrypted with Windows DPAPI.").size(12).color(t::MUTED),
        ]
        .spacing(6);

        let transport = column![
            text("Transport").font(t::SEMIBOLD).size(12).color(t::SUBTLE),
            segmented(Transport::ALL.map(|tr| (
                tr.label(),
                tr == f.transport,
                Message::Form(FormField::Transport(tr))
            ))),
        ]
        .spacing(6);
        let latency = column![
            row![
                text("Latency buffer")
                    .font(t::SEMIBOLD)
                    .size(12)
                    .color(t::SUBTLE)
                    .width(Length::Fill),
                text(format!("{} ms", f.latency_ms))
                    .font(t::MONO)
                    .size(12)
                    .color(t::AMBER),
            ],
            slider(0..=2000, f.latency_ms, |v| Message::Form(FormField::Latency(v))).step(50u32),
            text("Lower is closer to live. Higher rides out Wi-Fi drops.")
                .size(12)
                .color(t::MUTED),
        ]
        .spacing(8)
        .width(Length::Fill);

        let mut actions = row![space::horizontal()].spacing(10);
        if let Some(id) = editing {
            actions = actions.push(
                button(row![icon(Icon::Trash, 16.0, t::ON_DANGER_CONTAINER), text("Delete").size(13)].spacing(8))
                    .on_press(Message::DeleteCamera(id))
                    .padding([9, 14])
                    .style(t::danger),
            );
        }
        actions = actions
            .push(
                button(text("Cancel").size(13))
                    .on_press(Message::Navigate(match editing {
                        Some(id) => Screen::Live(id),
                        None => Screen::Cameras,
                    }))
                    .padding([9, 16])
                    .style(t::secondary),
            )
            .push(
                button(text("Save camera").font(t::SEMIBOLD).size(13))
                    .on_press(Message::SaveForm)
                    .padding([9, 16])
                    .style(t::primary),
            );

        let form = column![
            field(
                "Name",
                "Front door",
                &f.name,
                FormField::Name,
                None,
                f.name_error,
                false
            ),
            field(
                "RTSP URL",
                "rtsp://192.168.1.20:554/stream1",
                &f.url,
                FormField::Url,
                Some("Any username and password in the URL move to the fields below."),
                f.url_error,
                true
            ),
            field(
                "Sub stream URL (optional)",
                "rtsp://192.168.1.20:554/stream2",
                &f.sub_url,
                FormField::SubUrl,
                Some("Lower resolution stream used by Sub and in Multiview."),
                None,
                true
            ),
            row![
                field("Username", "admin", &f.username, FormField::Username, None, None, false).width(Length::Fill),
                password.width(Length::Fill),
            ]
            .spacing(12),
            field(
                "Remote URL (optional)",
                "rtsp://my-home.example.net:8554/stream1",
                &f.remote_url,
                FormField::RemoteUrl,
                Some("Used away from home, for example over a VPN or port forward."),
                f.remote_error,
                true
            ),
            field(
                "Remote sub stream URL (optional)",
                "rtsp://my-home.example.net:8554/stream2",
                &f.remote_sub_url,
                FormField::RemoteSubUrl,
                None,
                None,
                true
            ),
            switch_row(
                "Use Remote URL",
                "Play the Remote address instead of the Home one",
                f.use_remote,
                |v| { Message::Form(FormField::UseRemote(v)) }
            ),
            row![transport, latency].spacing(24).align_y(Alignment::Start),
            switch_row(
                "Auto-reconnect",
                "Retry with backoff when the stream drops",
                f.auto_reconnect,
                |v| { Message::Form(FormField::AutoReconnect(v)) }
            ),
            switch_row("Start muted", "Audio stays off until you unmute", f.start_muted, |v| {
                Message::Form(FormField::StartMuted(v))
            }),
            switch_row("Favourite", "Show under the Favourites filter", f.favourite, |v| {
                Message::Form(FormField::Favourite(v))
            }),
            actions,
        ]
        .spacing(16)
        .max_width(620);

        let discovery = panel(
            "Found on your network",
            column![
                text("ONVIF and XMEye discovery arrives in a later step.")
                    .size(13)
                    .color(t::MUTED),
            ]
            .into(),
        );

        column![
            row![
                icon_button(Icon::Back, Message::Navigate(Screen::Cameras)),
                text(title).font(t::BOLD).size(22)
            ]
            .spacing(14)
            .align_y(Alignment::Center),
            scrollable(row![form, container(discovery).width(420)].spacing(32)).height(Length::Fill),
        ]
        .spacing(24)
        .padding([16, 24])
        .into()
    }

    // ---------- Settings ----------

    fn settings_view(&self) -> El<'_> {
        let s = &self.settings;
        let tog = |label: &'static str, hint: &'static str, on: bool, which: SettingToggle| {
            switch_row(label, hint, on, move |v| Message::Setting(which, v))
        };
        let sections = column![
            section(
                "PLAYBACK",
                vec![
                    tog(
                        "Hardware decoding",
                        "D3D11 video decoding. Turn off if video is green or frozen.",
                        s.hardware_decoding,
                        SettingToggle::HardwareDecoding
                    ),
                    tog(
                        "Sub stream in Multiview",
                        "Saves bandwidth with many cameras on screen",
                        s.sub_in_multiview,
                        SettingToggle::SubInMultiview
                    ),
                    tog(
                        "Auto picture in picture",
                        "Pop the live camera into a floating window when you minimise",
                        s.auto_pip,
                        SettingToggle::AutoPip
                    ),
                ]
            ),
            section(
                "PRIVACY",
                vec![
                    tog(
                        "App lock",
                        "Windows Hello (face, fingerprint or PIN)",
                        s.app_lock,
                        SettingToggle::AppLock
                    ),
                    tog(
                        "Hide from screen capture",
                        "Blank the window in screenshots and screen sharing",
                        s.hide_from_capture,
                        SettingToggle::HideFromCapture
                    ),
                ]
            ),
            section(
                "RECORDING",
                vec![tog(
                    "Allow recording",
                    "Show Record and Download buttons",
                    s.allow_recording,
                    SettingToggle::AllowRecording
                )]
            ),
            section(
                "ALERTS",
                vec![
                    tog(
                        "Offline camera alerts",
                        "Windows notification when a camera stops answering",
                        s.offline_alerts,
                        SettingToggle::OfflineAlerts
                    ),
                    tog(
                        "Run in system tray",
                        "Keep checking cameras after the window is closed",
                        s.run_in_tray,
                        SettingToggle::RunInTray
                    ),
                    tog(
                        "Start with Windows",
                        "Launch minimised to the tray",
                        s.start_with_windows,
                        SettingToggle::StartWithWindows
                    ),
                ]
            ),
            section(
                "UPDATES",
                vec![
                    row![
                        column![
                            text(format!("Version {}", env!("CARGO_PKG_VERSION"))).size(14),
                            text("Checks GitHub Releases.").size(12).color(t::MUTED),
                        ]
                        .width(Length::Fill)
                    ]
                    .padding([14, 18])
                    .into(),
                    tog(
                        "Check automatically",
                        "Once a day",
                        s.auto_update,
                        SettingToggle::AutoUpdate
                    ),
                ]
            ),
            section(
                "STORAGE",
                vec![
                    row![
                        column![
                            text("Camera list").size(14),
                            text(self.store.path().display().to_string())
                                .font(t::MONO)
                                .size(11)
                                .color(t::MUTED),
                        ]
                        .width(Length::Fill)
                    ]
                    .padding([14, 18])
                    .into()
                ]
            ),
        ]
        .spacing(18)
        .max_width(860);

        column![
            text("Settings").font(t::BOLD).size(30),
            scrollable(sections).height(Length::Fill),
        ]
        .spacing(20)
        .padding([24, 32])
        .into()
    }
}

// ---------- shared pieces ----------

fn empty<'a>(title: &'a str, hint: Option<&'a str>) -> El<'a> {
    let mut col = column![
        icon(Icon::Camera, 36.0, t::OUTLINE),
        text(title).font(t::SEMIBOLD).size(18)
    ]
    .spacing(10)
    .align_x(Alignment::Center)
    .max_width(420);
    if let Some(h) = hint {
        col = col.push(text(h).size(13).color(t::MUTED).center());
    }
    container(col).center(Length::Fill).into()
}

fn status_dot<'a>(color: Color, size: f32) -> El<'a> {
    container(space::horizontal())
        .width(size)
        .height(size)
        .style(t::dot(color))
        .into()
}

fn badge<'a>(label: &'a str, style: fn(&iced::Theme) -> container::Style) -> El<'a> {
    container(text(label).font(t::MONO).size(11))
        .padding([3, 7])
        .style(style)
        .into()
}

fn chip<'a>(label: String, selected: bool, msg: Message) -> El<'a> {
    button(text(label).font(t::SEMIBOLD).size(13))
        .on_press(msg)
        .padding([7, 14])
        .style(t::chip(selected))
        .into()
}

fn segmented<'a, const N: usize>(options: [(&'a str, bool, Message); N]) -> El<'a> {
    let mut r = Row::new().spacing(2);
    for (label, selected, msg) in options {
        r = r.push(
            button(text(label).font(t::SEMIBOLD).size(13))
                .on_press(msg)
                .padding([5, 12])
                .style(t::segment(selected)),
        );
    }
    container(r).padding(3).style(t::segmented_group).into()
}

fn icon_button<'a>(ic: Icon, msg: Message) -> El<'a> {
    button(icon(ic, 18.0, t::ON_INK))
        .on_press(msg)
        .padding(9)
        .style(t::icon_button)
        .into()
}

fn primary_button<'a>(ic: Icon, label: &'a str, msg: Option<Message>) -> El<'a> {
    button(
        row![icon(ic, 16.0, t::ON_AMBER), text(label).font(t::SEMIBOLD).size(13)]
            .spacing(8)
            .align_y(Alignment::Center),
    )
    .on_press_maybe(msg)
    .padding([10, 16])
    .style(t::primary)
    .into()
}

fn panel<'a>(title: &'a str, inner: El<'a>) -> El<'a> {
    container(column![text(title).font(t::SEMIBOLD).size(13), inner].spacing(12))
        .padding(16)
        .width(Length::Fill)
        .style(t::card)
        .into()
}

fn kv<'a>(k: &'a str, v: &str) -> El<'a> {
    row![
        text(k).font(t::MONO).size(11).color(t::MUTED).width(Length::Fill),
        text(v.to_owned()).font(t::MONO).size(11),
    ]
    .into()
}

fn switch_row<'a>(label: &'a str, hint: &'a str, on: bool, msg: impl Fn(bool) -> Message + 'a) -> El<'a> {
    row![
        column![text(label).size(14), text(hint).size(12).color(t::MUTED)].width(Length::Fill),
        toggler(on).on_toggle(msg).size(22),
    ]
    .spacing(12)
    .align_y(Alignment::Center)
    .padding([14, 18])
    .into()
}

fn section<'a>(title: &'a str, rows: Vec<El<'a>>) -> El<'a> {
    let mut col = column![container(text(title).font(t::MONO).size(11).color(t::AMBER)).padding([14, 18])];
    for r in rows {
        col = col.push(r);
    }
    container(col).width(Length::Fill).style(t::card).into()
}

fn cast_menu<'a>() -> El<'a> {
    let item = |name: &'a str, kind: &'a str| {
        button(
            row![
                icon(Icon::Cast, 18.0, t::MUTED),
                column![
                    text(name).font(t::SEMIBOLD).size(13),
                    text(kind).font(t::MONO).size(10).color(t::MUTED)
                ]
            ]
            .spacing(10)
            .align_y(Alignment::Center),
        )
        .on_press(Message::ToggleCastMenu)
        .width(Length::Fill)
        .padding(10)
        .style(t::ghost)
    };
    container(
        column![
            row![
                text("Cast to").font(t::SEMIBOLD).size(13).width(Length::Fill),
                icon(Icon::Refresh, 15.0, t::MUTED)
            ]
            .padding([6, 8]),
            item("Searching for devices…", "Chromecast · DLNA"),
        ]
        .spacing(4),
    )
    .padding(8)
    .width(280)
    .style(t::card)
    .into()
}
