import type { Config } from "tailwindcss";

const config: Config = {
  content: [
    "./pages/**/*.{js,ts,jsx,tsx,mdx}",
    "./components/**/*.{js,ts,jsx,tsx,mdx}",
    "./app/**/*.{js,ts,jsx,tsx,mdx}",
  ],
  theme: {
    extend: {
      colors: {
        border: "hsl(var(--border))",
        input: "hsl(var(--input))",
        ring: "hsl(var(--ring))",
        background: "hsl(var(--background))",
        foreground: "hsl(var(--foreground))",
        info: "hsl(var(--info))",
        communication: "hsl(var(--communication))",
        card: {
          DEFAULT: "hsl(var(--card))",
          foreground: "hsl(var(--card-foreground))",
        },
        popover: {
          DEFAULT: "hsl(var(--popover))",
          foreground: "hsl(var(--popover-foreground))",
        },
        primary: {
          DEFAULT: "hsl(var(--primary))",
          foreground: "hsl(var(--primary-foreground))",
        },
        secondary: {
          DEFAULT: "hsl(var(--secondary))",
          foreground: "hsl(var(--secondary-foreground))",
        },
        muted: {
          DEFAULT: "hsl(var(--muted))",
          foreground: "hsl(var(--muted-foreground))",
        },
        destructive: {
          DEFAULT: "hsl(var(--destructive))",
          foreground: "hsl(var(--destructive-foreground))",
        },
        success: {
          DEFAULT: "hsl(var(--success))",
          foreground: "hsl(var(--success-foreground))",
        },
        warning: {
          DEFAULT: "hsl(var(--warning))",
          foreground: "hsl(var(--warning-foreground))",
        },
        ai: {
          DEFAULT: "hsl(var(--ai))",
          foreground: "hsl(var(--ai-foreground))",
        },
        sidebar: {
          DEFAULT: "hsl(var(--sidebar))",
          foreground: "hsl(var(--sidebar-foreground))",
          primary: "hsl(var(--sidebar-primary))",
          "primary-foreground": "hsl(var(--sidebar-primary-foreground))",
          accent: "hsl(var(--sidebar-accent))",
          "accent-foreground": "hsl(var(--sidebar-accent-foreground))",
          border: "hsl(var(--sidebar-border))",
          ring: "hsl(var(--sidebar-ring))",
        },
        encre: 'hsl(var(--commerce-ink, 192.558 72.881% 11.569%) / <alpha-value>)',
        primaire: {
          DEFAULT: 'hsl(var(--commerce-primary, 192.632 73.077% 20.392%) / <alpha-value>)',
          hover: 'hsl(var(--commerce-primary-hover, 192.787 75.309% 15.882%) / <alpha-value>)',
          focus: 'hsl(var(--commerce-primary, 192.632 73.077% 20.392%) / .35)',
        },
        or: {
          DEFAULT: 'hsl(var(--commerce-warning, 43.957 80.952% 54.706%) / <alpha-value>)',
          encre: 'hsl(var(--commerce-warning, 44.409 79.874% 31.176%) / <alpha-value>)',
          fond: 'var(--commerce-warning-surface, rgba(233, 183, 46, 0.12))',
          border: 'var(--commerce-warning-border, rgba(233, 183, 46, 0.40))',
        },
        fond: 'hsl(var(--commerce-bg, 160.000 14.286% 95.882%) / <alpha-value>)',
        surface: {
          DEFAULT: 'hsl(var(--commerce-surface, 0.000 0.000% 100.000%) / <alpha-value>)',
          hover: 'hsl(var(--commerce-surface-hover, 160.000 23.077% 97.451%) / <alpha-value>)',
        },
        bordure: 'hsl(var(--commerce-border, 171.429 12.281% 88.824%) / <alpha-value>)',
        succes: 'hsl(var(--commerce-success, 159.789 63.758% 29.216%) / <alpha-value>)',
        danger: {
          DEFAULT: 'hsl(var(--commerce-danger, 4.724 63.819% 39.020%) / <alpha-value>)',
          fond: 'var(--commerce-danger-surface, #FBEFEE)',
        },
        muet: 'hsl(var(--commerce-muted, 172.941 8.629% 38.627%) / <alpha-value>)',
        'signal-ia': 'hsl(var(--commerce-warning, 43.957 80.952% 54.706%) / <alpha-value>)',
        brand: {
          50: '#F3F6F5',
          100: '#DFE6E5',
          200: '#BFDBFE',
          300: '#93C5FD',
          400: '#5A6B69',
          500: '#0E4A5A',
          600: '#0A3A47',
          700: '#082A33',
          800: '#061E24',
          900: '#041418',
          950: '#020A0C',
        },
        accent: {
          DEFAULT: "hsl(var(--accent))",
          foreground: "hsl(var(--accent-foreground))",
          teal: '#0F766E',
          emerald: '#059669',
          violet: 'rgb(124, 58, 237)',
          fuchsia: '#C026D3',
          amber: '#D97706',
          rose: '#E11D48',
        },
        dark: {
          50: '#F8FAFC',
          100: '#F1F5F9',
          200: '#E2E8F0',
          300: '#CBD5E1',
          400: '#94A3B8',
          500: '#64748B',
          600: '#475569',
          700: '#334155',
          800: '#1E293B',
          900: '#0F172A',
          950: '#0A0F1E',
        }
      },
      fontFamily: {
        sans: ['var(--font-inter)', 'var(--font-arabic)', 'system-ui', 'sans-serif'],
      },
      boxShadow: {
        'premium': '0 10px 28px -20px rgba(15, 23, 42, 0.22)',
        'glow-primary': '0 14px 34px -22px rgba(14, 74, 90, 0.45)',
        'glow-accent': '0 14px 34px -22px rgba(5, 150, 105, 0.55)',
      },
      backgroundImage: {
        'gradient-radial': 'radial-gradient(var(--tw-gradient-stops))',
        'gradient-conic': 'conic-gradient(from 180deg at 50% 50%, var(--tw-gradient-stops))',
        'premium-gradient': 'linear-gradient(135deg, #082A33 0%, #0E4A5A 52%, #1B7A5A 100%)',
        'dark-gradient': 'linear-gradient(135deg, #111827 0%, #0F172A 100%)',
      },
      animationDelay: {
        '0': '0ms',
        '200': '200ms',
        '400': '400ms',
        '600': '600ms',
        '800': '800ms',
        '1000': '1000ms',
        '2000': '2000ms',
        '4000': '4000ms',
      },
      animation: {
        'pulse-soft': 'pulse 2s cubic-bezier(0.4, 0, 0.6, 1) infinite',
        'blob': 'blob 7s infinite',
        'fade-in-up': 'fadeInUp 0.6s cubic-bezier(0.16, 1, 0.3, 1) forwards',
        'pulse-slow': 'pulse 4s cubic-bezier(0.4, 0, 0.6, 1) infinite',
        'shimmer': 'shimmer 2s linear infinite',
        'slide-in-left': 'slideInLeft 0.5s cubic-bezier(0.16, 1, 0.3, 1) forwards',
        'scale-in': 'scaleIn 0.4s cubic-bezier(0.16, 1, 0.3, 1) forwards',
      },
      keyframes: {
        blob: {
          '0%': { transform: 'translate(0px, 0px) scale(1)' },
          '33%': { transform: 'translate(30px, -50px) scale(1.1)' },
          '66%': { transform: 'translate(-20px, 20px) scale(0.9)' },
          '100%': { transform: 'translate(0px, 0px) scale(1)' },
        },
        fadeInUp: {
          '0%': { opacity: '0', transform: 'translateY(20px)' },
          '100%': { opacity: '1', transform: 'translateY(0)' },
        },
        shimmer: {
          '100%': { transform: 'translateX(100%)' },
        },
        slideInLeft: {
          '0%': { opacity: '0', transform: 'translateX(-20px)' },
          '100%': { opacity: '1', transform: 'translateX(0)' },
        },
        scaleIn: {
          '0%': { opacity: '0', transform: 'scale(0.95)' },
          '100%': { opacity: '1', transform: 'scale(1)' },
        }
      }
    },
  },
  plugins: [
    function ({ addUtilities, theme }: { addUtilities: any; theme: any }) {
      const delays = theme('animationDelay') ?? {};
      const utilities = Object.entries(delays).reduce((acc, [key, value]) => {
        acc[`.animation-delay-${key}`] = { 'animation-delay': String(value) };
        return acc;
      }, {} as Record<string, Record<string, string>>);
      addUtilities(utilities);
    },
  ],
};
export default config;
