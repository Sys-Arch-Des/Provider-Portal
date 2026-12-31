// Room photos (PP-ROOM-S05). Room Service checks each file by its content, resizes it to a 1600 px WebP with a
// 400 px thumbnail and keeps up to 10 per room; the first is the cover.
//  - useRoomPhotos: Edit a room. A photo is saved as soon as it is picked or removed.
//  - usePendingPhotos: Add a room. Photos wait in the browser until the room exists, then upload in order.
import { useCallback, useEffect, useRef, useState } from 'react';
import { useFilePicker } from '../../../components/headless/useFilePicker';
import { HttpError } from '../../../services/http/httpClient';
import { useRoomService } from '../services/RoomServiceContext';
import type { RoomImageView, RoomView } from '../types';

export const PHOTO_ACCEPT = ['image/jpeg', 'image/png', 'image/webp'];
export const PHOTO_MAX_BYTES = 10 * 1024 * 1024; // room.images.max-size in room-service
export const MAX_PHOTOS = 10; // room.images.max-per-room

/** One tile in the photo grid. */
export interface PhotoTile {
  key: string;
  src: string;
  alt: string;
  /** saved: on the server · waiting: picked, sent when the room is saved · uploading / removing: in progress */
  state: 'saved' | 'waiting' | 'uploading' | 'removing';
}

export function photoErrorMessage(error: unknown): string {
  if (error instanceof HttpError) {
    if (error.status === 400) return 'This file could not be used as a photo. Use a JPEG, PNG or WebP image.';
    if (error.status === 413) return 'The photo must be 10 MB or smaller.';
    if (error.code === 'VERSION_CONFLICT') return 'The room was being changed at the same moment. Try the photo again.';
    if (error.status === 409) return `A room can have at most ${MAX_PHOTOS} photos.`;
    if (error.status === 403 || error.status === 404) return 'This room is no longer yours or no longer exists.';
    if (error.status === 503) return 'Photos can’t be saved right now. Try again in a moment.';
  }
  return 'The photo could not be uploaded. Try again.';
}

const LIMIT_MESSAGE = `A room can have at most ${MAX_PHOTOS} photos.`;

/** A local preview of a picked file; empty where the browser can't make one (tests). */
function previewOf(file: File): string {
  return typeof URL.createObjectURL === 'function' ? URL.createObjectURL(file) : '';
}

function release(src: string) {
  if (src.startsWith('blob:')) URL.revokeObjectURL(src);
}

const byOrder = (images: RoomImageView[]) => [...images].sort((a, b) => a.sortOrder - b.sortOrder);

export function useRoomPhotos(room: RoomView) {
  const service = useRoomService();
  const [images, setImages] = useState(() => byOrder(room.images));
  const [uploads, setUploads] = useState<{ key: string; src: string }[]>([]);
  const [removing, setRemoving] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  // Several files can be picked at once: count them here, before React has re-rendered.
  const used = useRef(room.images.length);
  const queue = useRef<Promise<void>>(Promise.resolve());
  const counter = useRef(0);
  const roomId = room.roomId;

  const upload = useCallback(
    (file: File) => {
      if (used.current >= MAX_PHOTOS) {
        setError(LIMIT_MESSAGE);
        return;
      }
      used.current += 1;
      setError(null);
      const key = `upload-${++counter.current}`;
      const src = previewOf(file);
      setUploads((current) => [...current, { key, src }]);
      // One at a time, so the photos keep the order they were picked in.
      queue.current = queue.current.then(async () => {
        try {
          const updated = await service.uploadRoomImage(roomId, file);
          setImages(byOrder(updated.images));
        } catch (e) {
          used.current -= 1;
          setError(photoErrorMessage(e));
        } finally {
          setUploads((current) => current.filter((u) => u.key !== key));
          release(src);
        }
      });
    },
    [service, roomId],
  );

  const remove = useCallback(
    async (imageId: string) => {
      setRemoving(imageId);
      setError(null);
      try {
        const updated = await service.removeRoomImage(roomId, imageId);
        used.current -= 1;
        setImages(byOrder(updated.images));
      } catch (e) {
        setError(e instanceof HttpError && e.status === 503
          ? 'Photos can’t be changed right now. Try again in a moment.'
          : 'The photo could not be removed. Try again.');
      } finally {
        setRemoving(null);
      }
    },
    [service, roomId],
  );

  const picker = useFilePicker({ accept: PHOTO_ACCEPT, maxBytes: PHOTO_MAX_BYTES, onFile: upload, multiple: true });

  const tiles: PhotoTile[] = [
    ...images.map((image): PhotoTile => ({
      key: image.imageId,
      src: image.thumbUrl,
      alt: image.altText ?? '',
      state: removing === image.imageId ? 'removing' : 'saved',
    })),
    ...uploads.map((u): PhotoTile => ({ key: u.key, src: u.src, alt: '', state: 'uploading' })),
  ];

  return {
    tiles,
    canAdd: tiles.length < MAX_PHOTOS,
    busy: uploads.length > 0 || removing !== null,
    error: picker.error ?? error,
    open: picker.open,
    inputProps: picker.inputProps,
    remove: (key: string) => void remove(key),
  };
}

export function usePendingPhotos() {
  const service = useRoomService();
  const [photos, setPhotos] = useState<{ key: string; file: File; src: string }[]>([]);
  const [limitError, setLimitError] = useState<string | null>(null);
  const [uploading, setUploading] = useState<string | null>(null);
  const used = useRef(0);
  const counter = useRef(0);
  const latest = useRef(photos);
  useEffect(() => {
    latest.current = photos;
  }, [photos]);

  // Free the previews when the page closes.
  useEffect(() => () => latest.current.forEach((p) => release(p.src)), []);

  const add = useCallback((file: File) => {
    if (used.current >= MAX_PHOTOS) {
      setLimitError(LIMIT_MESSAGE);
      return;
    }
    used.current += 1;
    setLimitError(null);
    const key = `photo-${++counter.current}`;
    setPhotos((current) => [...current, { key, file, src: previewOf(file) }]);
  }, []);

  const remove = useCallback((key: string) => {
    used.current -= 1;
    setLimitError(null);
    setPhotos((current) => {
      current.filter((p) => p.key === key).forEach((p) => release(p.src));
      return current.filter((p) => p.key !== key);
    });
  }, []);

  /** Uploads the photos to the new room, in order. Returns how many could not be uploaded. */
  const uploadTo = useCallback(
    async (roomId: string): Promise<number> => {
      let failed = 0;
      for (const photo of latest.current) {
        setUploading(photo.key);
        try {
          await service.uploadRoomImage(roomId, photo.file);
        } catch {
          failed += 1;
        }
      }
      setUploading(null);
      return failed;
    },
    [service],
  );

  const picker = useFilePicker({ accept: PHOTO_ACCEPT, maxBytes: PHOTO_MAX_BYTES, onFile: add, multiple: true });

  const tiles: PhotoTile[] = photos.map((p) => ({
    key: p.key,
    src: p.src,
    alt: p.file.name,
    state: uploading === p.key ? 'uploading' : 'waiting',
  }));

  return {
    tiles,
    count: photos.length,
    canAdd: photos.length < MAX_PHOTOS,
    error: picker.error ?? limitError,
    open: picker.open,
    inputProps: picker.inputProps,
    remove,
    uploadTo,
  };
}
