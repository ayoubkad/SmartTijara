'use client';

import React, { useRef } from 'react';
import { AnimatePresence, motion, useReducedMotion, type Variants } from 'framer-motion';
import { usePathname } from 'next/navigation';

const routeOrder: Record<string, number> = {
  '/auth/login': 0,
  '/auth/register': 1,
};

const pageVariants: Variants = {
  enter: (direction: number) => ({
    opacity: 0,
    x: direction >= 0 ? 28 : -28,
    filter: 'blur(8px)',
  }),
  center: {
    opacity: 1,
    x: 0,
    filter: 'blur(0px)',
  },
  exit: (direction: number) => ({
    opacity: 0,
    x: direction >= 0 ? -28 : 28,
    filter: 'blur(8px)',
  }),
};

const reducedMotionVariants: Variants = {
  enter: { opacity: 0 },
  center: { opacity: 1 },
  exit: { opacity: 0 },
};

export default function AuthRouteTransition({ children }: { children: React.ReactNode }) {
  const pathname = usePathname();
  const reduceMotion = useReducedMotion();
  const currentOrder = routeOrder[pathname] ?? 0;
  const previousOrderRef = useRef(currentOrder);
  const directionRef = useRef(0);

  if (previousOrderRef.current !== currentOrder) {
    directionRef.current = currentOrder > previousOrderRef.current ? 1 : -1;
    previousOrderRef.current = currentOrder;
  }

  return (
    <AnimatePresence mode="wait" initial={false} custom={directionRef.current}>
      <motion.div
        key={pathname}
        custom={directionRef.current}
        variants={reduceMotion ? reducedMotionVariants : pageVariants}
        initial="enter"
        animate="center"
        exit="exit"
        transition={
          reduceMotion
            ? { duration: 0.18 }
            : { duration: 0.42, ease: [0.22, 1, 0.36, 1] }
        }
      >
        {children}
      </motion.div>
    </AnimatePresence>
  );
}
