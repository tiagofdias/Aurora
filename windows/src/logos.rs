//! Movie and series posters: fetched on demand for the rows on screen, decoded off the
//! interface thread, shrunk to thumbnail size and kept in a bounded cache.

use slint::{Image, Rgba8Pixel, SharedPixelBuffer};
use std::cell::RefCell;
use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Condvar, Mutex};

const QUEUE_MAX: usize = 48; // requests waiting to download; older ones are dropped

/// How big images are kept and how many of them.
#[derive(Clone, Copy)]
pub struct CacheSize {
    /// Images are shrunk to fit this box (px).
    pub max_w: u32,
    pub max_h: u32,
    /// Decoded images kept in memory; the oldest go first.
    pub capacity: usize,
    pub workers: usize,
}

/// Movie and series posters: a 2:3 box, about 190 KB each, 64 kept (12 MB).
pub const POSTERS: CacheSize = CacheSize { max_w: 180, max_h: 270, capacity: 64, workers: 3 };

enum Slot {
    Pending,
    Ready(Image),
    Failed,
}

struct Queue {
    jobs: Mutex<VecDeque<String>>,
    ready: Condvar,
}

pub struct LogoCache {
    size: CacheSize,
    slots: RefCell<HashMap<String, Slot>>,
    order: RefCell<VecDeque<String>>,
    queue: Arc<Queue>,
}

pub type Delivered = Box<dyn Fn(String, Option<SharedPixelBuffer<Rgba8Pixel>>) + Send + Sync>;

impl LogoCache {
    /// `deliver` runs on a worker thread and must hand the result to the
    /// interface thread, which then calls [`LogoCache::finish`].
    pub fn new(size: CacheSize, deliver: Delivered) -> Self {
        let queue = Arc::new(Queue { jobs: Mutex::new(VecDeque::new()), ready: Condvar::new() });
        let deliver = Arc::new(deliver);
        for n in 0..size.workers {
            let q = queue.clone();
            let deliver = deliver.clone();
            std::thread::Builder::new()
                .name(format!("logo-{n}"))
                .stack_size(256 * 1024)
                .spawn(move || loop {
                    let url = {
                        let mut jobs = q.jobs.lock().unwrap();
                        loop {
                            // Newest first: those are the rows the user is looking at.
                            if let Some(u) = jobs.pop_back() {
                                break u;
                            }
                            jobs = q.ready.wait(jobs).unwrap();
                        }
                    };
                    let result = fetch(&url, size);
                    deliver(url, result);
                })
                .ok();
        }
        Self { size, slots: RefCell::new(HashMap::new()), order: RefCell::new(VecDeque::new()), queue }
    }

    /// Returns the logo if it is decoded, and asks for it otherwise.
    pub fn get(&self, url: &str) -> Option<Image> {
        if let Some(slot) = self.slots.borrow().get(url) {
            return match slot {
                Slot::Ready(img) => Some(img.clone()),
                _ => None,
            };
        }
        if !(url.starts_with("http://") || url.starts_with("https://")) {
            self.slots.borrow_mut().insert(url.to_string(), Slot::Failed);
            return None;
        }
        self.slots.borrow_mut().insert(url.to_string(), Slot::Pending);
        let mut jobs = self.queue.jobs.lock().unwrap();
        jobs.push_back(url.to_string());
        while jobs.len() > QUEUE_MAX {
            if let Some(old) = jobs.pop_front() {
                // Forget it, so it is asked for again when it scrolls back into view.
                self.slots.borrow_mut().remove(&old);
            }
        }
        drop(jobs);
        self.queue.ready.notify_one();
        None
    }

    pub fn is_pending(&self, url: &str) -> bool {
        matches!(self.slots.borrow().get(url), Some(Slot::Pending))
    }

    pub fn finish(&self, url: String, pixels: Option<SharedPixelBuffer<Rgba8Pixel>>) {
        let mut slots = self.slots.borrow_mut();
        match pixels {
            Some(px) => {
                slots.insert(url.clone(), Slot::Ready(Image::from_rgba8(px)));
                let mut order = self.order.borrow_mut();
                order.push_back(url);
                while order.len() > self.size.capacity {
                    if let Some(old) = order.pop_front() {
                        slots.remove(&old);
                    }
                }
            }
            None => {
                slots.insert(url, Slot::Failed);
            }
        }
    }
}

fn fetch(url: &str, size: CacheSize) -> Option<SharedPixelBuffer<Rgba8Pixel>> {
    let bytes = crate::net::get_bytes_small(url).ok()?;
    let img = image::load_from_memory(&bytes).ok()?;
    drop(bytes);
    let img = if img.width() > size.max_w || img.height() > size.max_h { img.thumbnail(size.max_w, size.max_h) } else { img };
    let rgba = img.to_rgba8();
    Some(SharedPixelBuffer::clone_from_slice(rgba.as_raw(), rgba.width(), rgba.height()))
}
