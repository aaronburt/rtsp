//! Application state, messages and update logic.

use std::collections::HashSet;

use iced::Task;

use crate::crypto;
use crate::model::{self, Camera, Filter, Transport};
use crate::store::CameraStore;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Screen {
    Cameras,
    Live(u64),
    Multiview,
    Recordings,
    Playback,
    /// Add (None) or edit (Some(id)) a camera.
    Form(Option<u64>),
    Settings,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum Layout {
    One,
    #[default]
    TwoByTwo,
    TwoByThree,
    ThreeByThree,
    FourByFour,
}

impl Layout {
    pub const ALL: [Layout; 5] = [
        Layout::One,
        Layout::TwoByTwo,
        Layout::TwoByThree,
        Layout::ThreeByThree,
        Layout::FourByFour,
    ];

    pub fn label(self) -> &'static str {
        match self {
            Layout::One => "1",
            Layout::TwoByTwo => "2×2",
            Layout::TwoByThree => "2×3",
            Layout::ThreeByThree => "3×3",
            Layout::FourByFour => "4×4",
        }
    }

    /// (columns, rows)
    pub fn shape(self) -> (usize, usize) {
        match self {
            Layout::One => (1, 1),
            Layout::TwoByTwo => (2, 2),
            Layout::TwoByThree => (3, 2),
            Layout::ThreeByThree => (3, 3),
            Layout::FourByFour => (4, 4),
        }
    }

    pub fn capacity(self) -> usize {
        let (c, r) = self.shape();
        c * r
    }
}

#[derive(Debug, Clone, Default)]
pub struct Form {
    pub name: String,
    pub url: String,
    pub sub_url: String,
    pub username: String,
    pub password: String,
    pub show_password: bool,
    pub transport: Transport,
    pub latency_ms: u32,
    pub auto_reconnect: bool,
    pub start_muted: bool,
    pub favourite: bool,
    pub remote_url: String,
    pub remote_sub_url: String,
    pub use_remote: bool,
    pub name_error: Option<&'static str>,
    pub url_error: Option<&'static str>,
    pub remote_error: Option<&'static str>,
}

impl Form {
    fn blank() -> Self {
        Self {
            latency_ms: Camera::DEFAULT_LATENCY_MS,
            auto_reconnect: true,
            start_muted: true,
            ..Default::default()
        }
    }

    fn from_camera(c: &Camera) -> Self {
        Self {
            name: c.name.clone(),
            url: c.url.clone(),
            sub_url: c.sub_url.clone().unwrap_or_default(),
            username: c.username.clone(),
            password: c.password.clone(),
            show_password: false,
            transport: c.transport,
            latency_ms: c.latency_ms,
            auto_reconnect: c.auto_reconnect,
            start_muted: c.start_muted,
            favourite: c.favourite,
            remote_url: c.remote_url.clone().unwrap_or_default(),
            remote_sub_url: c.remote_sub_url.clone().unwrap_or_default(),
            use_remote: c.use_remote,
            name_error: None,
            url_error: None,
            remote_error: None,
        }
    }

    /// Moves any credentials typed into a URL into their own fields.
    fn absorb_credentials(&mut self) {
        let (url, user, pass) = model::split_credentials(&self.url);
        self.url = url;
        if let Some(u) = user {
            self.username = u;
        }
        if let Some(p) = pass {
            self.password = p;
        }
        for other in [&mut self.sub_url, &mut self.remote_url, &mut self.remote_sub_url] {
            if !other.trim().is_empty() {
                *other = model::split_credentials(other).0;
            }
        }
    }

    fn validate(&mut self) -> bool {
        self.name_error = self.name.trim().is_empty().then_some("Enter a name.");
        self.url_error = (!model::is_rtsp_url(&self.url)).then_some("Enter an rtsp:// address.");
        self.remote_error = (!self.remote_url.trim().is_empty() && !model::is_rtsp_url(&self.remote_url))
            .then_some("Enter an rtsp:// address.");
        self.name_error.is_none() && self.url_error.is_none() && self.remote_error.is_none()
    }
}

#[derive(Debug, Clone)]
pub enum FormField {
    Name(String),
    Url(String),
    SubUrl(String),
    Username(String),
    Password(String),
    ShowPassword(bool),
    Transport(Transport),
    Latency(u32),
    AutoReconnect(bool),
    StartMuted(bool),
    Favourite(bool),
    RemoteUrl(String),
    RemoteSubUrl(String),
    UseRemote(bool),
}

#[derive(Debug, Clone, Default)]
pub struct Settings {
    pub hardware_decoding: bool,
    pub sub_in_multiview: bool,
    pub auto_pip: bool,
    pub app_lock: bool,
    pub hide_from_capture: bool,
    pub allow_recording: bool,
    pub offline_alerts: bool,
    pub run_in_tray: bool,
    pub start_with_windows: bool,
    pub auto_update: bool,
}

#[derive(Debug, Clone, Copy)]
pub enum SettingToggle {
    HardwareDecoding,
    SubInMultiview,
    AutoPip,
    AppLock,
    HideFromCapture,
    AllowRecording,
    OfflineAlerts,
    RunInTray,
    StartWithWindows,
    AutoUpdate,
}

#[derive(Debug, Clone)]
pub enum Message {
    Navigate(Screen),
    Search(String),
    Filter(Filter),
    ToggleFavourite(u64),
    Form(FormField),
    SaveForm,
    DeleteCamera(u64),
    Layout(Layout),
    MultiviewPage(isize),
    UseSubStream(bool),
    ToggleMute,
    ToggleCastMenu,
    Setting(SettingToggle, bool),
}

pub struct App {
    pub store: CameraStore,
    pub cameras: Vec<Camera>,
    pub offline: HashSet<u64>,
    pub screen: Screen,
    pub search: String,
    pub filter: Filter,
    pub form: Form,
    pub layout: Layout,
    pub multiview_page: usize,
    pub use_sub: bool,
    pub muted: bool,
    pub cast_menu_open: bool,
    pub settings: Settings,
    pub error: Option<String>,
}

impl App {
    pub fn new() -> (Self, Task<Message>) {
        let store = CameraStore::new(CameraStore::default_path(), crypto::platform_cipher());
        let (cameras, error) = match store.load() {
            Ok(c) => (c, None),
            Err(e) => (Vec::new(), Some(e.to_string())),
        };
        (Self::with(store, cameras, error), Task::none())
    }

    pub fn with(store: CameraStore, cameras: Vec<Camera>, error: Option<String>) -> Self {
        Self {
            store,
            cameras,
            offline: HashSet::new(),
            screen: Screen::Cameras,
            search: String::new(),
            filter: Filter::All,
            form: Form::blank(),
            layout: Layout::default(),
            multiview_page: 0,
            use_sub: false,
            muted: true,
            cast_menu_open: false,
            settings: Settings {
                hardware_decoding: true,
                sub_in_multiview: true,
                auto_pip: true,
                allow_recording: true,
                auto_update: true,
                ..Default::default()
            },
            error,
        }
    }

    pub fn title(&self) -> String {
        let page = match self.screen {
            Screen::Cameras => "Cameras".to_owned(),
            Screen::Live(id) => self.camera(id).map(|c| c.name.clone()).unwrap_or_default(),
            Screen::Multiview => "Multiview".to_owned(),
            Screen::Recordings => "Recordings".to_owned(),
            Screen::Playback => "DVR playback".to_owned(),
            Screen::Form(None) => "Add camera".to_owned(),
            Screen::Form(Some(_)) => "Edit camera".to_owned(),
            Screen::Settings => "Settings".to_owned(),
        };
        format!("RTSP — {page}")
    }

    pub fn camera(&self, id: u64) -> Option<&Camera> {
        self.cameras.iter().find(|c| c.id == id)
    }

    pub fn visible(&self) -> Vec<&Camera> {
        model::visible(&self.cameras, self.filter, &self.search, |id| {
            self.offline.contains(&id)
        })
    }

    pub fn ordered(&self) -> Vec<&Camera> {
        model::visible(&self.cameras, Filter::All, "", |_| false)
    }

    pub fn multiview_pages(&self) -> usize {
        self.cameras.len().div_ceil(self.layout.capacity()).max(1)
    }

    fn persist(&mut self) {
        self.error = self.store.save(&self.cameras).err().map(|e| e.to_string());
    }

    pub fn update(&mut self, message: Message) -> Task<Message> {
        match message {
            Message::Navigate(screen) => {
                match screen {
                    Screen::Form(None) => self.form = Form::blank(),
                    Screen::Form(Some(id)) => {
                        if let Some(c) = self.camera(id) {
                            self.form = Form::from_camera(c);
                        }
                    }
                    Screen::Live(id) => {
                        self.muted = self.camera(id).map(|c| c.start_muted).unwrap_or(true);
                        self.cast_menu_open = false;
                    }
                    _ => {}
                }
                self.screen = screen;
            }
            Message::Search(q) => self.search = q,
            Message::Filter(f) => self.filter = f,
            Message::ToggleFavourite(id) => {
                if let Some(c) = self.cameras.iter_mut().find(|c| c.id == id) {
                    c.favourite = !c.favourite;
                }
                self.persist();
            }
            Message::Form(field) => self.update_form(field),
            Message::SaveForm => {
                self.form.absorb_credentials();
                if self.form.validate() {
                    self.save_form();
                }
            }
            Message::DeleteCamera(id) => {
                self.cameras.retain(|c| c.id != id);
                self.persist();
                self.screen = Screen::Cameras;
            }
            Message::Layout(l) => {
                self.layout = l;
                self.multiview_page = 0;
            }
            Message::MultiviewPage(delta) => {
                let pages = self.multiview_pages() as isize;
                self.multiview_page = (self.multiview_page as isize + delta).rem_euclid(pages) as usize;
            }
            Message::UseSubStream(sub) => self.use_sub = sub,
            Message::ToggleMute => self.muted = !self.muted,
            Message::ToggleCastMenu => self.cast_menu_open = !self.cast_menu_open,
            Message::Setting(which, on) => {
                let s = &mut self.settings;
                *match which {
                    SettingToggle::HardwareDecoding => &mut s.hardware_decoding,
                    SettingToggle::SubInMultiview => &mut s.sub_in_multiview,
                    SettingToggle::AutoPip => &mut s.auto_pip,
                    SettingToggle::AppLock => &mut s.app_lock,
                    SettingToggle::HideFromCapture => &mut s.hide_from_capture,
                    SettingToggle::AllowRecording => &mut s.allow_recording,
                    SettingToggle::OfflineAlerts => &mut s.offline_alerts,
                    SettingToggle::RunInTray => &mut s.run_in_tray,
                    SettingToggle::StartWithWindows => &mut s.start_with_windows,
                    SettingToggle::AutoUpdate => &mut s.auto_update,
                } = on;
            }
        }
        Task::none()
    }

    fn update_form(&mut self, field: FormField) {
        let f = &mut self.form;
        match field {
            FormField::Name(v) => {
                f.name = v;
                f.name_error = None;
            }
            FormField::Url(v) => {
                f.url = v;
                f.url_error = None;
            }
            FormField::SubUrl(v) => f.sub_url = v,
            FormField::Username(v) => f.username = v,
            FormField::Password(v) => f.password = v,
            FormField::ShowPassword(v) => f.show_password = v,
            FormField::Transport(v) => f.transport = v,
            FormField::Latency(v) => f.latency_ms = v,
            FormField::AutoReconnect(v) => f.auto_reconnect = v,
            FormField::StartMuted(v) => f.start_muted = v,
            FormField::Favourite(v) => f.favourite = v,
            FormField::RemoteUrl(v) => {
                f.remote_url = v;
                f.remote_error = None;
            }
            FormField::RemoteSubUrl(v) => f.remote_sub_url = v,
            FormField::UseRemote(v) => f.use_remote = v,
        }
    }

    fn save_form(&mut self) {
        let f = self.form.clone();
        let editing = match self.screen {
            Screen::Form(id) => id,
            _ => None,
        };
        let sub = f.sub_url.trim();
        let opt = |s: &str| {
            let s = s.trim();
            (!s.is_empty()).then(|| s.to_owned())
        };
        let fields = |c: &mut Camera| {
            c.name = f.name.trim().to_owned();
            c.url = f.url.trim().to_owned();
            c.sub_url = (!sub.is_empty()).then(|| sub.to_owned());
            c.username = f.username.clone();
            c.password = f.password.clone();
            c.transport = f.transport;
            c.latency_ms = f.latency_ms;
            c.auto_reconnect = f.auto_reconnect;
            c.start_muted = f.start_muted;
            c.favourite = f.favourite;
            c.remote_url = opt(&f.remote_url);
            c.remote_sub_url = opt(&f.remote_sub_url);
            c.use_remote = f.use_remote;
        };
        let id = match editing.and_then(|id| self.cameras.iter_mut().find(|c| c.id == id)) {
            Some(existing) => {
                fields(existing);
                existing.id
            }
            None => {
                let id = self.cameras.iter().map(|c| c.id).max().unwrap_or(0) + 1;
                let order = self.cameras.iter().map(|c| c.sort_order + 1).max().unwrap_or(0);
                let mut c = Camera {
                    id,
                    name: String::new(),
                    url: String::new(),
                    sub_url: None,
                    username: String::new(),
                    password: String::new(),
                    transport: Transport::Tcp,
                    latency_ms: Camera::DEFAULT_LATENCY_MS,
                    auto_reconnect: true,
                    start_muted: true,
                    favourite: false,
                    sort_order: order,
                    remote_url: None,
                    remote_sub_url: None,
                    use_remote: false,
                };
                fields(&mut c);
                self.cameras.push(c);
                id
            }
        };
        self.persist();
        self.screen = Screen::Live(id);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::Passthrough;

    fn app() -> (App, tempfile::TempDir) {
        let dir = tempfile::tempdir().unwrap();
        let store = CameraStore::new(dir.path().join("cameras.json"), Box::new(Passthrough));
        (App::with(store, Vec::new(), None), dir)
    }

    fn type_form(app: &mut App, name: &str, url: &str) {
        let _ = app.update(Message::Form(FormField::Name(name.into())));
        let _ = app.update(Message::Form(FormField::Url(url.into())));
    }

    #[test]
    fn adding_a_camera_moves_credentials_and_saves() {
        let (mut app, _dir) = app();
        let _ = app.update(Message::Navigate(Screen::Form(None)));
        type_form(&mut app, " Front Door ", "rtsp://admin:pw@10.0.0.5/s1");
        let _ = app.update(Message::SaveForm);
        assert_eq!(app.cameras.len(), 1);
        let c = &app.cameras[0];
        assert_eq!((c.name.as_str(), c.url.as_str()), ("Front Door", "rtsp://10.0.0.5/s1"));
        assert_eq!((c.username.as_str(), c.password.as_str()), ("admin", "pw"));
        assert_eq!(app.screen, Screen::Live(c.id));
        assert_eq!(app.store.load().unwrap(), app.cameras);
    }

    #[test]
    fn invalid_form_shows_errors_and_saves_nothing() {
        let (mut app, _dir) = app();
        let _ = app.update(Message::Navigate(Screen::Form(None)));
        type_form(&mut app, "", "http://nope");
        let _ = app.update(Message::SaveForm);
        assert!(app.cameras.is_empty());
        assert!(app.form.name_error.is_some() && app.form.url_error.is_some());
    }

    #[test]
    fn editing_keeps_id_and_order() {
        let (mut app, _dir) = app();
        let _ = app.update(Message::Navigate(Screen::Form(None)));
        type_form(&mut app, "A", "rtsp://10.0.0.1/s");
        let _ = app.update(Message::SaveForm);
        let id = app.cameras[0].id;
        let _ = app.update(Message::Navigate(Screen::Form(Some(id))));
        let _ = app.update(Message::Form(FormField::Name("B".into())));
        let _ = app.update(Message::SaveForm);
        assert_eq!(app.cameras.len(), 1);
        assert_eq!((app.cameras[0].id, app.cameras[0].name.as_str()), (id, "B"));
    }

    #[test]
    fn multiview_pages_wrap() {
        let (mut app, _dir) = app();
        for i in 0..5 {
            let _ = app.update(Message::Navigate(Screen::Form(None)));
            type_form(&mut app, &format!("C{i}"), &format!("rtsp://10.0.0.{i}/s"));
            let _ = app.update(Message::SaveForm);
        }
        let _ = app.update(Message::Layout(Layout::TwoByTwo));
        assert_eq!(app.multiview_pages(), 2);
        let _ = app.update(Message::MultiviewPage(1));
        assert_eq!(app.multiview_page, 1);
        let _ = app.update(Message::MultiviewPage(1));
        assert_eq!(app.multiview_page, 0);
        let _ = app.update(Message::MultiviewPage(-1));
        assert_eq!(app.multiview_page, 1);
    }
}
