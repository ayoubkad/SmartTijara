package com.smarttijara.instagram;

import java.net.InetAddress;

final class InetAddressPolicy {
    private InetAddressPolicy() {}

    private record Ipv4Octets(int first, int second, int third) {
        static Ipv4Octets from(byte[] bytes) {
            return new Ipv4Octets(bytes[0] & 255, bytes[1] & 255, bytes[2] & 255);
        }
    }

    private record Ipv6Header(int first, int second, int third, int fourth) {
        static Ipv6Header from(byte[] bytes) {
            return new Ipv6Header(bytes[0] & 255, bytes[1] & 255, bytes[2] & 255, bytes[3] & 255);
        }
    }

    static boolean isPublicAddress(InetAddress address) {
        if (isSpecialAddress(address)) return false;
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) return isPublicIpv4(Ipv4Octets.from(bytes));
        if (bytes.length == 16) return isPublicIpv6(Ipv6Header.from(bytes));
        return false;
    }

    private static boolean isSpecialAddress(InetAddress address) {
        if (address == null || address.isAnyLocalAddress()) return true;
        if (address.isLoopbackAddress() || address.isLinkLocalAddress()) return true;
        return address.isSiteLocalAddress() || address.isMulticastAddress();
    }

    private static boolean isPublicIpv4(Ipv4Octets octets) {
        if (isDisallowedFirstOctet(octets)) return false;
        if (isCarrierGradeOrLinkLocalIpv4(octets)) return false;
        if (isPrivate172Ipv4(octets)) return false;
        return !isReserved192Ipv4(octets) && !isBenchmarkOrTestNetIpv4(octets);
    }

    private static boolean isDisallowedFirstOctet(Ipv4Octets octets) {
        int first = octets.first();
        if (first == 0 || first == 10) return true;
        return first == 127 || first >= 224;
    }

    private static boolean isCarrierGradeOrLinkLocalIpv4(Ipv4Octets octets) {
        if (octets.first() == 100) return octets.second() >= 64 && octets.second() <= 127;
        return octets.first() == 169 && octets.second() == 254;
    }

    private static boolean isPrivate172Ipv4(Ipv4Octets octets) {
        return octets.first() == 172 && octets.second() >= 16 && octets.second() <= 31;
    }

    private static boolean isReserved192Ipv4(Ipv4Octets octets) {
        if (octets.first() != 192) return false;
        if (octets.second() == 168) return true;
        if (octets.second() == 0) return octets.third() == 0 || octets.third() == 2;
        return octets.second() == 88 && octets.third() == 99;
    }

    private static boolean isBenchmarkOrTestNetIpv4(Ipv4Octets octets) {
        if (octets.first() == 198) return is198Reserved(octets);
        return octets.first() == 203 && octets.second() == 0 && octets.third() == 113;
    }

    private static boolean is198Reserved(Ipv4Octets octets) {
        if (octets.second() == 18 || octets.second() == 19) return true;
        return octets.second() == 51 && octets.third() == 100;
    }

    private static boolean isPublicIpv6(Ipv6Header header) {
        if ((header.first() & 224) != 32) return false;
        if (isSpecial2001Or2002Ipv6(header)) return false;
        return !is6BoneIpv6(header);
    }

    private static boolean isSpecial2001Or2002Ipv6(Ipv6Header header) {
        if (header.first() != 32) return false;
        if (header.second() == 2) return true;
        if (header.second() != 1) return false;
        return isSpecial2001Subrange(header);
    }

    private static boolean isSpecial2001Subrange(Ipv6Header header) {
        return header.third() <= 1 || (header.third() == 13 && header.fourth() == 184);
    }

    private static boolean is6BoneIpv6(Ipv6Header header) {
        return header.first() == 63 && header.second() == 255 && (header.third() & 240) == 0;
    }
}
