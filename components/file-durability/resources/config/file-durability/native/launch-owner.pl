# Title: Miniforge.ai
# Copyright 2025-2026 Christopher Lester. Licensed under Apache 2.0.
use strict;
use warnings;
use Config;
use Fcntl qw(F_GETLK F_WRLCK O_RDONLY O_NOFOLLOW O_NONBLOCK SEEK_SET S_ISREG);
use constant REFUSED => 64;
use constant JAVA_WHOLE_FILE => 9223372036854775807;

# Ask the kernel from a different process. Opening and closing a second
# descriptor in the parent would drop that process's POSIX record locks.
@ARGV == 3 && $Config{ptrsize} == 8 or exit REFUSED;
my ($path, $device, $inode) = @ARGV;
my ($start, $size) = (0, 0);
sysopen(my $lock, $path, O_RDONLY | O_NOFOLLOW | O_NONBLOCK) or exit REFUSED;
my ($dev, $ino, $mode, $links) = stat($lock);
defined($mode) && S_ISREG($mode) && $links == 1 or exit REFUSED;
$dev eq $device && $ino eq $inode or exit REFUSED;

# struct flock: Darwin sys/fcntl.h and Linux asm-generic/fcntl.h (LP64).
my ($format, @fields);
if ($^O eq 'darwin') {
    $format = 'q q i s s';
    @fields = ($start, $size, 0, F_WRLCK, SEEK_SET);
} elsif ($^O eq 'linux' && $Config{archname} =~ /^(?:x86_64|aarch64)-/) {
    $format = 's s x4 q q i x4';
    @fields = (F_WRLCK, SEEK_SET, $start, $size, 0);
} else {
    exit REFUSED;
}
my $query = pack($format, @fields);
defined(fcntl($lock, F_GETLK, $query)) or exit REFUSED;
$fields[$^O eq 'darwin' ? 2 : 4] = getppid();
my @observed = unpack($format, $query);
# FileChannel.tryLock() covers [0, Long.MAX_VALUE); some runtimes encode it as through EOF.
my $length = $^O eq 'darwin' ? 1 : 3;
$observed[$length] == 0 || $observed[$length] == JAVA_WHOLE_FILE or exit REFUSED;
for my $i (0 .. $#fields) {
    next if $i == $length;
    $observed[$i] == $fields[$i] or exit REFUSED;
}
print "verified\n";
