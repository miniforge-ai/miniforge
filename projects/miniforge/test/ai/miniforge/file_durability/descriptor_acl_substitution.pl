# Title: Miniforge.ai
# Copyright 2025-2026 Christopher Lester (christopher@miniforge.ai)
# Licensed under the Apache License, Version 2.0.
use strict;
use warnings;
use Fcntl qw(O_RDONLY O_WRONLY O_CREAT O_EXCL O_NOFOLLOW F_GETFD F_SETFD FD_CLOEXEC);
use constant REFUSED => 64;
@ARGV == 7 or exit REFUSED;
my ($path, $retained, $script, $owner, $selector, $kind, $selected) = @ARGV;
$owner eq 'held' || $owner eq 'replacement' || $owner eq 'denied' || $owner eq 'absent' or exit REFUSED;
$kind eq 'file' || $kind eq 'directory' or exit REFUSED;
sub create_node {
    my ($path, $kind) = @_;
    if ($kind eq 'directory') {
        mkdir($path, 0700) or exit REFUSED;
        return;
    }
    sysopen(my $created, $path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0600) or exit REFUSED;
    close($created) or exit REFUSED;
}
create_node($path, $kind);
sysopen(my $held, $path, O_RDONLY | O_NOFOLLOW) or exit REFUSED;
my $flags = fcntl($held, F_GETFD, 0);
defined($flags) && defined(fcntl($held, F_SETFD, $flags & ~FD_CLOEXEC)) or exit REFUSED;
rename($path, $retained) or exit REFUSED;
create_node($path, $kind);
my $target = $owner eq 'replacement' ? $path : $retained;
my $entry = $owner eq 'denied' ? 'everyone deny writeextattr' : 'everyone allow readattr';
if ($owner ne 'absent') {
    system('/bin/chmod', '+a', $entry, $target) == 0 or exit REFUSED;
}
my $number = $selected eq 'held-fd' ? fileno($held) : $selected;
my $subject = $selector eq '--descriptors' ? $number : $path;
exec '/usr/bin/osascript', '-l', 'JavaScript', '-e', $script, '--', $selector, $subject;
exit REFUSED;
