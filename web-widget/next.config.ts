import type { NextConfig } from 'next';

const nextConfig: NextConfig = {
  poweredByHeader: false,

  compress: true,

  reactStrictMode: true,

  productionBrowserSourceMaps: false,

  images: {
    formats: ['image/avif', 'image/webp'],
    deviceSizes: [640, 750, 828, 1080, 1200, 1920, 2048, 3840],
    imageSizes: [16, 32, 48, 64, 96, 128, 256, 384],
    minimumCacheTTL: 60,
    remotePatterns: [
      {
        protocol: 'https',
        // ProductController uploads through CloudinaryStorageServiceImpl.
        hostname: 'res.cloudinary.com',
        port: '',
        pathname: '/*/image/upload/**',
      },
    ],
  },

  experimental: {
    optimizeCss: true,
    optimizePackageImports: ['lucide-react', 'framer-motion', 'react-virtuoso'],
    scrollRestoration: true,
  },

  compiler: {
    removeConsole: process.env.NODE_ENV === 'production' ? { exclude: ['error', 'warn'] } : false,
  },

  headers: async () => [
    {
      source: '/(.*)',
      headers: [
        { key: 'X-Frame-Options', value: 'DENY' },
        { key: 'X-Content-Type-Options', value: 'nosniff' },
        { key: 'Referrer-Policy', value: 'strict-origin-when-cross-origin' },
        { key: 'Permissions-Policy', value: 'camera=(), microphone=(), geolocation=()' },
      ],
    },
    // Next owns chunk caching: no-store in development, immutable only for
    // content-hashed production assets. Caching dev page.js breaks hydration
    // after client modules are added because its URL stays the same.
  ],
};

export default nextConfig;
