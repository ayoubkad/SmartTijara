export interface ProductMediaItem {
  id: string;
  mediaType: 'image' | 'video';
  publicId: string;
  url: string;
  deliveryUrl: string;
  thumbnailUrl?: string | null;
  durationSeconds?: number | null;
  bytes?: number | null;
  position: number;
  isCover: boolean;
}

export interface Product {
  id: string;
  name: string;
  price: number;
  stockQuantity: number;
  coverImageUrl?: string;
  images?: ProductMediaItem[];
  video?: ProductMediaItem | null;
  description?: string;
  category?: string;
}
